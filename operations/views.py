from datetime import date
from decimal import Decimal, InvalidOperation
from functools import wraps

from django.contrib import messages
from django.contrib.auth.decorators import login_required
from django.core.exceptions import PermissionDenied, ValidationError
from django.core.paginator import Paginator
from django.db import IntegrityError, transaction
from django.db.models import F, Q, Sum
from django.shortcuts import get_object_or_404, redirect, render
from django.utils import timezone
from django.views.decorators.http import require_POST

from accounts.models import Store
from inventory.models import Product
from .forms import (OrderForm, OrderLineSet, PaymentForm, ReceiptForm, RecipeForm,
                    RecipeLineSet, StockChangeForm, SupplierForm)
from .models import Batch, Component, Movement, Order, Payment, Recipe, Supplier
from .services import change_order, lock_shop, order_payment_total, receive, reconcile, reserve_order, write_off


def shop_view(fn):
    @login_required
    @wraps(fn)
    def inner(request, *args, **kwargs):
        if not request.user.can_use_catalog:
            raise PermissionDenied
        store = Store.objects.filter(pk=request.user.store_id or 1).first()
        if store is None:
            return render(request, "operations/unconfigured.html", status=503)
        return fn(request, store, *args, **kwargs)
    return inner


def manager(request):
    return request.user.can_manage_shop


def must_manage(request):
    if not manager(request):
        raise PermissionDenied


def form_page(request, title, form, back, *, lines=None):
    return render(request, "operations/form.html", {"title": title, "form": form, "back": back, "lines": lines})


def page(items, request, size=25):
    return Paginator(items, size).get_page(request.GET.get("page"))


@shop_view
def stock(request, store):
    q = request.GET.get("q", "").strip()[:100]
    today = timezone.localdate()
    products = Product.objects.filter(is_active=True).annotate(
        available=Sum("batch__available", filter=Q(batch__store=store) &
                      (Q(batch__expires_on__isnull=True) | Q(batch__expires_on__gte=today)), default=0)
    )
    products = products.order_by("name", "pk")
    batches = Batch.objects.filter(store=store, available__gt=0).select_related("product", "supplier")
    if q:
        products = products.filter(Q(name__icontains=q) | Q(sku__icontains=q))
        batches = batches.filter(Q(product__name__icontains=q) | Q(product__sku__icontains=q))
    moves = Movement.objects.filter(batch__store=store).select_related("batch__product")
    return render(request, "operations/stock.html", {
        "products": page(products, request), "batches": batches.order_by(
            F("expires_on").asc(nulls_last=True), "arrived_on", "pk")[:30],
        "movements": moves[:15], "q": q, "can_manage": manager(request), "today": today,
        "low": products.filter(low_stock_threshold__gt=0, available__lte=F("low_stock_threshold")).count(),
        "expired": batches.filter(expires_on__lt=today).count(),
    })


@shop_view
def supplier(request, store):
    must_manage(request)
    form = SupplierForm(request.POST if request.method == "POST" else None)
    if form.is_valid():
        try:
            with transaction.atomic():
                lock_shop(store)
                Supplier.objects.create(store=store, **form.cleaned_data)
        except IntegrityError:
            form.add_error("name", "Поставщик с таким названием уже есть.")
        else:
            messages.success(request, "Поставщик добавлен.")
            return redirect("operations:receipt")
    return form_page(request, "Новый поставщик", form, "operations:stock")


@shop_view
def receipt(request, store):
    must_manage(request)
    form = ReceiptForm(request.POST if request.method == "POST" else None,
                       store=store, initial={"arrived_on": timezone.localdate()})
    if form.is_valid():
        try:
            receive(store, request.user, **form.cleaned_data)
        except ValidationError as exc:
            form.add_error(None, exc)
        else:
            messages.success(request, "Приход записан. Остатки обновлены.")
            return redirect("operations:stock")
    return form_page(request, "Приход товара", form, "operations:stock")


@shop_view
def stock_change(request, store, pk):
    must_manage(request)
    batch = get_object_or_404(Batch.objects.select_related("product"), pk=pk, store=store)
    form = StockChangeForm(request.POST if request.method == "POST" else None)
    if form.is_valid():
        action, quantity, reason = (form.cleaned_data[k] for k in ("action", "quantity", "reason"))
        try:
            if action == "count":
                reconcile(store, request.user, batch, quantity, reason, form.cleaned_data["request_key"])
            else:
                write_off(store, request.user, batch, quantity, reason, form.cleaned_data["request_key"])
        except ValidationError as exc:
            form.add_error(None, exc)
        else:
            messages.success(request, "Движение сохранено.")
            return redirect("operations:stock")
    return form_page(request, f"{batch.product.name}: партия #{batch.pk}, остаток {batch.available}", form, "operations:stock")


@shop_view
def sales(request, store):
    status = request.GET.get("status")
    orders = Order.objects.filter(store=store).select_related("customer")
    if status in Order.Status.values:
        orders = orders.filter(status=status)
    return render(request, "operations/sales.html", {
        "orders": page(orders, request), "status": status, "statuses": Order.Status.choices,
        "recipes": Recipe.objects.filter(store=store, active=True)[:30], "can_manage": manager(request),
    })


@shop_view
def recipes(request, store, pk=None):
    must_manage(request)
    current = get_object_or_404(Recipe, pk=pk, store=store) if pk is not None else None
    data = request.POST if request.method == "POST" else None
    initial = list(current.components.values("product", "quantity")) if current else []
    form, lines = RecipeForm(data, instance=current), RecipeLineSet(data, initial=initial)
    if request.method == "POST" and form.is_valid() and lines.is_valid():
        with transaction.atomic():
            lock_shop(store)
            recipe = form.save(commit=False)
            recipe.store = store
            recipe.save()
            if current:
                recipe.components.all().delete()
            Component.objects.bulk_create([
                Component(recipe=recipe, product=line.cleaned_data["product"], quantity=line.cleaned_data["quantity"])
                for line in lines if line.cleaned_data and line.cleaned_data.get("product") and not line.cleaned_data.get("DELETE")
            ])
        messages.success(request, "Состав букета сохранён.")
        return redirect("operations:sales")
    return form_page(request, "Состав букета" if current else "Новый состав букета", form, "operations:sales", lines=lines)


@shop_view
def order_new(request, store):
    data = request.POST if request.method == "POST" else None
    form = OrderForm(data, store=store)
    lines = OrderLineSet(data, form_kwargs={"store": store})
    if request.method == "POST" and form.is_valid() and lines.is_valid():
        try:
            order = reserve_order(store, request.user, [f.cleaned_data for f in lines if f.cleaned_data],
                                  **form.cleaned_data)
        except ValidationError as exc:
            form.add_error(None, exc)
        else:
            messages.success(request, "Заказ создан. Позиции зарезервированы.")
            return redirect("operations:order", pk=order.pk)
    return form_page(request, "Новый заказ", form, "operations:sales", lines=lines)


@shop_view
def order_view(request, store, pk):
    order = get_object_or_404(Order.objects.select_related("customer").prefetch_related("lines", "payments"),
                              pk=pk, store=store)
    paid = order_payment_total(order)
    return render(request, "operations/order.html", {
        "order": order, "paid": paid, "due": order.total - paid,
        "payment_form": PaymentForm(initial={"amount": order.total - paid}), "can_manage": manager(request),
    })


@require_POST
@shop_view
def order_action(request, store, pk, action):
    get_object_or_404(Order, pk=pk, store=store)
    kwargs = {}
    if action == "pay":
        form = PaymentForm(request.POST)
        if not form.is_valid():
            messages.error(request, "Проверьте способ и сумму оплаты.")
            return redirect("operations:order", pk=pk)
        kwargs = form.cleaned_data
    elif action == "cancel":
        kwargs["refunded"] = request.POST.get("refunded") == "yes"
        try:
            raw = request.POST.get("expected_refund", "")
            if len(raw) > 24:
                raise InvalidOperation
            value = Decimal(raw)
            if value.is_finite():
                kwargs["expected_refund"] = value
        except InvalidOperation:
            pass
    try:
        change_order(store, request.user, pk, action, **kwargs)
    except ValidationError as exc:
        messages.error(request, "; ".join(exc.messages))
    else:
        messages.success(request, {"pay": "Оплата записана.", "complete": "Продажа завершена.",
                                   "cash_sale": "Оплата наличными записана, продажа завершена.",
                                   "cancel": "Заказ отменён. Резерв возвращён на склад."}[action])
    return redirect("operations:order", pk=pk)


@shop_view
def report(request, store):
    must_manage(request)
    day = timezone.localdate()
    try:
        day = date.fromisoformat(request.GET.get("date", day.isoformat()))
    except ValueError:
        messages.error(request, "Неверная дата отчёта.")
    payments = Payment.objects.filter(order__store=store)
    received = {r["method"]: r["total"] for r in payments.filter(created_at__date=day).values("method").annotate(total=Sum("amount"))}
    refunded = {r["method"]: r["total"] for r in payments.filter(refunded_at__date=day).values("method").annotate(total=Sum("amount"))}
    result = [(label, received.get(key, 0), refunded.get(key, 0), received.get(key, 0) - refunded.get(key, 0))
              for key, label in Payment.Method.choices]
    waste = Movement.objects.filter(batch__store=store, kind__in=(Movement.Kind.WASTE, Movement.Kind.ADJUST), created_at__date=day)
    losses = sum((-m.quantity * m.batch.unit_cost for m in waste.select_related("batch")), Decimal(0))
    reserved = Order.objects.filter(store=store, status=Order.Status.RESERVED).prefetch_related("payments")
    unpaid = [o for o in reserved if order_payment_total(o) < o.total]
    return render(request, "operations/report.html", {
        "day": day.isoformat(), "result": result, "net": sum(r[3] for r in result), "losses": losses,
        "unpaid_count": len(unpaid), "unpaid_total": sum((o.total-order_payment_total(o) for o in unpaid), Decimal(0)),
        "complete_count": Order.objects.filter(store=store, completed_at__date=day).count(),
    })
