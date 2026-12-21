from django.conf import settings
from django.db import models
from django.db.models import F, Q
from django.urls import reverse
from django.utils import timezone


class Supplier(models.Model):
    store = models.ForeignKey("accounts.Store", on_delete=models.PROTECT)
    name = models.CharField("Поставщик", max_length=120)
    contact = models.CharField("Контакт", max_length=120, blank=True)

    class Meta:
        ordering = ["name", "pk"]
        constraints = [models.UniqueConstraint(fields=["store", "name"], name="ops_supplier_unique")]

    def __str__(self):
        return self.name


class Batch(models.Model):
    store = models.ForeignKey("accounts.Store", on_delete=models.PROTECT)
    product = models.ForeignKey("inventory.Product", on_delete=models.PROTECT)
    supplier = models.ForeignKey(Supplier, on_delete=models.PROTECT)
    arrived_on = models.DateField(default=timezone.localdate)
    expires_on = models.DateField(null=True, blank=True)
    received = models.PositiveIntegerField()
    available = models.PositiveIntegerField()
    unit_cost = models.DecimalField(max_digits=10, decimal_places=2)
    request_key = models.UUIDField(null=True, blank=True)
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        constraints = [models.CheckConstraint(
            condition=Q(received__gt=0, available__lte=F("received"), unit_cost__gte=0),
            name="ops_batch_within_received",
        ), models.UniqueConstraint(fields=["store", "request_key"], name="ops_batch_request_key")]
        indexes = [models.Index(fields=["store", "product", "arrived_on"])]


class Recipe(models.Model):
    store = models.ForeignKey("accounts.Store", on_delete=models.PROTECT)
    name = models.CharField("Название букета", max_length=150)
    price = models.DecimalField("Цена продажи, сом", max_digits=10, decimal_places=2)
    active = models.BooleanField(default=True)

    class Meta:
        ordering = ["name", "pk"]
        constraints = [models.CheckConstraint(condition=Q(price__gte=0), name="ops_recipe_price")]

    def __str__(self):
        return self.name


class Component(models.Model):
    recipe = models.ForeignKey(Recipe, on_delete=models.CASCADE, related_name="components")
    product = models.ForeignKey("inventory.Product", on_delete=models.PROTECT)
    quantity = models.PositiveIntegerField()

    class Meta:
        constraints = [
            models.UniqueConstraint(fields=["recipe", "product"], name="ops_component_unique"),
            models.CheckConstraint(condition=Q(quantity__gt=0), name="ops_component_positive"),
        ]


class Order(models.Model):
    class Status(models.TextChoices):
        RESERVED = "reserved", "В резерве"
        COMPLETED = "completed", "Продан"
        CANCELLED = "cancelled", "Отменён"

    class Delivery(models.TextChoices):
        PICKUP = "pickup", "Самовывоз"
        COURIER = "courier", "Доставка"

    store = models.ForeignKey("accounts.Store", on_delete=models.PROTECT)
    customer = models.ForeignKey("customers.Customer", null=True, blank=True, on_delete=models.PROTECT,
                                 related_name="orders")
    actor = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.PROTECT)
    status = models.CharField(max_length=10, choices=Status.choices, default=Status.RESERVED)
    delivery = models.CharField(max_length=10, choices=Delivery.choices, default=Delivery.PICKUP)
    address = models.CharField(max_length=250, blank=True)
    due_at = models.DateTimeField(null=True, blank=True)
    note = models.CharField(max_length=300, blank=True)
    total = models.DecimalField(max_digits=12, decimal_places=2, default=0)
    cost = models.DecimalField(max_digits=12, decimal_places=2, default=0)
    created_at = models.DateTimeField(auto_now_add=True)
    completed_at = models.DateTimeField(null=True, blank=True)
    cancelled_at = models.DateTimeField(null=True, blank=True)
    request_key = models.UUIDField(null=True, blank=True)

    def get_absolute_url(self):
        return reverse("operations:order", args=[self.pk])

    class Meta:
        ordering = ["-created_at", "-pk"]
        indexes = [models.Index(fields=["store", "status", "created_at"])]
        constraints = [models.UniqueConstraint(fields=["store", "request_key"], name="ops_order_request_key")]


class OrderLine(models.Model):
    order = models.ForeignKey(Order, on_delete=models.PROTECT, related_name="lines")
    name = models.CharField(max_length=150)
    quantity = models.PositiveIntegerField()
    unit_price = models.DecimalField(max_digits=10, decimal_places=2)


class Movement(models.Model):
    class Kind(models.TextChoices):
        RECEIPT = "receipt", "Приход"
        WASTE = "waste", "Списание"
        RESERVE = "reserve", "Резерв заказа"
        RETURN = "return", "Возврат резерва"
        ADJUST = "adjust", "Корректировка"

    batch = models.ForeignKey(Batch, on_delete=models.PROTECT, related_name="movements")
    order = models.ForeignKey(Order, null=True, blank=True, on_delete=models.PROTECT, related_name="movements")
    actor = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.PROTECT)
    kind = models.CharField(max_length=10, choices=Kind.choices)
    quantity = models.IntegerField()
    reason = models.CharField(max_length=250, blank=True)
    request_key = models.UUIDField(null=True, blank=True)
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        ordering = ["-created_at", "-pk"]
        constraints = [models.CheckConstraint(condition=~Q(quantity=0), name="ops_movement_nonzero"),
                       models.UniqueConstraint(fields=["batch", "request_key"], name="ops_movement_request_key")]


class Payment(models.Model):
    class Method(models.TextChoices):
        CASH = "cash", "Наличные"
        CARD = "card", "Карта"
        TRANSFER = "transfer", "Перевод"

    order = models.ForeignKey(Order, on_delete=models.PROTECT, related_name="payments")
    actor = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.PROTECT)
    method = models.CharField(max_length=10, choices=Method.choices)
    amount = models.DecimalField(max_digits=12, decimal_places=2)
    refunded_at = models.DateTimeField(null=True, blank=True)
    request_key = models.UUIDField(null=True, blank=True)
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        constraints = [
            models.CheckConstraint(condition=Q(amount__gt=0), name="ops_payment_positive"),
            models.UniqueConstraint(fields=["order", "request_key"], name="ops_payment_request_key"),
        ]
