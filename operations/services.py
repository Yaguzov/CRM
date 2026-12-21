from collections import Counter
from decimal import Decimal

from django.core.exceptions import ValidationError
from django.db import transaction
from django.db.models import F
from django.utils import timezone

from accounts.models import Store
from inventory.models import Product
from .models import Batch, Movement, Order, OrderLine, Payment


def lock_shop(store):
    # One short write transaction per store, including operations spanning multiple SKUs.
    return Store.objects.select_for_update().get(pk=store.pk)


@transaction.atomic
def receive(store, actor, *, product, supplier, quantity, unit_cost, arrived_on, expires_on=None, request_key=None):
    lock_shop(store)
    if request_key:
        prior = Batch.objects.filter(store=store, request_key=request_key).first()
        if prior:
            return prior
    if supplier.store_id != store.pk or not product.is_active or quantity < 1 or unit_cost < 0:
        raise ValidationError("Проверьте товар, поставщика, количество и цену.")
    if arrived_on > timezone.localdate() or (expires_on and expires_on < arrived_on):
        raise ValidationError("Проверьте дату прихода и срок годности.")
    batch = Batch.objects.create(store=store, product=product, supplier=supplier, received=quantity,
                                 available=quantity, unit_cost=unit_cost, arrived_on=arrived_on, expires_on=expires_on, request_key=request_key)
    Movement.objects.create(batch=batch, actor=actor, kind=Movement.Kind.RECEIPT, quantity=quantity)
    return batch


def consume(store, actor, product, quantity, kind, *, reason="", order=None, batch_id=None, usable_on=None, request_key=None):
    if quantity < 1:
        raise ValidationError("Количество должно быть больше нуля.")
    qs = Batch.objects.filter(store=store, product=product, available__gt=0).select_for_update()
    if batch_id is not None:
        qs = qs.filter(pk=batch_id)
    if kind == Movement.Kind.RESERVE:
        qs = qs.filter(expires_on__isnull=True) | qs.filter(expires_on__gte=usable_on or timezone.localdate())
    batches = list(qs.order_by(F("expires_on").asc(nulls_last=True), "arrived_on", "pk"))
    if sum(b.available for b in batches) < quantity:
        raise ValidationError(f"Недостаточно доступного остатка: {product.name}.")
    cost = Decimal(0)
    for batch in batches:
        used = min(quantity, batch.available)
        batch.available -= used
        batch.save(update_fields=["available"])
        Movement.objects.create(batch=batch, actor=actor, order=order, kind=kind, quantity=-used, reason=reason, request_key=request_key)
        cost += used * batch.unit_cost
        quantity -= used
        if not quantity:
            break
    return cost


@transaction.atomic
def write_off(store, actor, batch, quantity, reason, request_key=None):
    lock_shop(store)
    if not reason.strip() or batch.store_id != store.pk:
        raise ValidationError("Укажите партию и причину списания.")
    if request_key and batch.movements.filter(request_key=request_key).exists():
        return None
    return consume(store, actor, batch.product, quantity, Movement.Kind.WASTE, reason=reason, batch_id=batch.pk,
                   request_key=request_key)


@transaction.atomic
def reconcile(store, actor, batch, counted, reason, request_key=None):
    lock_shop(store)
    try:
        item = Batch.objects.select_for_update().get(pk=batch.pk, store=store)
    except Batch.DoesNotExist as exc:
        raise ValidationError("Партия не найдена.") from exc
    if request_key and item.movements.filter(request_key=request_key).exists():
        return
    if not reason.strip() or counted < 0 or counted > item.available:
        raise ValidationError("Укажите причину и остаток не выше учётного. Излишек оформите приходом.")
    delta = counted - item.available
    if delta:
        item.available = counted
        item.save(update_fields=["available"])
        Movement.objects.create(batch=item, actor=actor, kind=Movement.Kind.ADJUST, quantity=delta, reason=reason,
                                request_key=request_key)


@transaction.atomic
def reserve_order(store, actor, lines, **details):
    lock_shop(store)
    if details.get("request_key"):
        existing = Order.objects.filter(store=store, request_key=details["request_key"]).first()
        if existing:
            if existing.actor_id != actor.pk:
                raise ValidationError("Обновите форму заказа.")
            return existing
    customer = details.get("customer")
    if customer and customer.store_id != store.pk:
        raise ValidationError("Клиент не принадлежит магазину.")
    if details.get("delivery") == Order.Delivery.COURIER and not details.get("address", "").strip():
        raise ValidationError("Укажите адрес доставки.")
    due_at = details.get("due_at")
    if due_at and due_at < timezone.now():
        raise ValidationError("Время выдачи должно быть в будущем.")
    usable_on = timezone.localtime(due_at).date() if due_at else timezone.localdate()
    if not lines:
        raise ValidationError("Добавьте хотя бы одну позицию.")
    order = Order.objects.create(store=store, actor=actor, **details)
    requirements = Counter()
    total = Decimal(0)
    for line in lines:
        product, recipe, qty = line["product"], line["recipe"], line["quantity"]
        if bool(product) == bool(recipe) or qty < 1:
            raise ValidationError("Для каждой позиции выберите товар или букет и укажите количество.")
        if product:
            if not product.is_active:
                raise ValidationError("Товар недоступен.")
            name, price = product.name, product.sale_price
            requirements[product.pk] += qty
        else:
            if recipe.store_id != store.pk or not recipe.active:
                raise ValidationError("Букет недоступен.")
            components = list(recipe.components.select_related("product"))
            if not components or any(not c.product.is_active for c in components):
                raise ValidationError("Проверьте состав букета.")
            name, price = recipe.name, recipe.price
            for component in components:
                requirements[component.product_id] += component.quantity * qty
        OrderLine.objects.create(order=order, name=name, quantity=qty, unit_price=price)
        total += price * qty
    products = Product.objects.in_bulk(requirements)
    cost = sum((consume(store, actor, products[pk], requirements[pk], Movement.Kind.RESERVE, order=order, usable_on=usable_on)
                for pk in sorted(requirements)), Decimal(0))
    order.total, order.cost = total, cost
    try:
        order.full_clean()
    except ValidationError as exc:
        raise ValidationError("Сумма или данные заказа превышают допустимый размер.") from exc
    order.save(update_fields=["total", "cost"])
    return order


def order_payment_total(order):
    return sum((p.amount for p in order.payments.all() if p.refunded_at is None), Decimal(0))


@transaction.atomic
def change_order(store, actor, pk, action, *, method=None, amount=None, refunded=False, expected_refund=None, request_key=None):
    lock_shop(store)
    order = Order.objects.select_for_update().get(pk=pk, store=store)
    if action == "pay" and request_key and order.payments.filter(request_key=request_key).exists():
        return order
    if order.status != Order.Status.RESERVED:
        raise ValidationError("Этот заказ уже закрыт.")
    paid = order_payment_total(order)
    if action == "pay":
        if method not in Payment.Method.values or not amount or amount <= 0 or amount > order.total - paid:
            raise ValidationError("Сумма оплаты должна быть больше нуля и не превышать остаток к оплате.")
        Payment.objects.create(order=order, actor=actor, amount=amount, method=method, request_key=request_key)
    elif action in ("complete", "cash_sale"):
        if action == "cash_sale":
            if paid or order.due_at or order.delivery != Order.Delivery.PICKUP:
                raise ValidationError("Быстрая продажа доступна только без предоплаты и доставки, без назначенного времени.")
            if order.total:
                Payment.objects.create(order=order, actor=actor, amount=order.total, method=Payment.Method.CASH)
            paid = order.total
        if paid != order.total:
            raise ValidationError("Перед завершением отметьте полную оплату.")
        if order.movements.filter(kind=Movement.Kind.RESERVE, batch__expires_on__lt=timezone.localdate()).exists():
            raise ValidationError("В резерве есть просроченная партия. Отмените заказ и оформите заново.")
        order.status = Order.Status.COMPLETED
        order.completed_at = timezone.now()
        order.save(update_fields=["status", "completed_at"])
    elif action == "cancel":
        if paid and (not refunded or expected_refund != paid):
            raise ValidationError("Сначала верните актуальную сумму клиенту. Если оплата изменилась, обновите страницу и проверьте сумму.")
        now = timezone.now()
        for movement in order.movements.filter(kind=Movement.Kind.RESERVE).select_related("batch"):
            batch = Batch.objects.select_for_update().get(pk=movement.batch_id)
            batch.available -= movement.quantity
            batch.save(update_fields=["available"])
            Movement.objects.create(batch=batch, order=order, actor=actor, kind=Movement.Kind.RETURN,
                                    quantity=-movement.quantity, reason="Отмена заказа")
        order.payments.filter(refunded_at__isnull=True).update(refunded_at=now)
        order.status, order.cancelled_at = Order.Status.CANCELLED, now
        order.save(update_fields=["status", "cancelled_at"])
    else:
        raise ValidationError("Неизвестное действие.")
    return order
