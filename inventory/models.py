from decimal import Decimal

from django.core.validators import MinValueValidator
from django.db import models


class Category(models.Model):
    name = models.CharField("название", max_length=100, unique=True)

    class Meta:
        ordering = ["name", "pk"]
        verbose_name = "категория"
        verbose_name_plural = "категории"

    def __str__(self):
        return self.name


class Product(models.Model):
    class Unit(models.TextChoices):
        STEM = "stem", "Стебель"
        PIECE = "piece", "Штука"

    category = models.ForeignKey(
        Category, on_delete=models.PROTECT, related_name="products", verbose_name="категория",
    )
    name = models.CharField("название", max_length=150)
    sku = models.CharField("артикул", max_length=32, unique=True)
    unit = models.CharField("единица", max_length=8, choices=Unit.choices, default=Unit.STEM)
    sale_price = models.DecimalField(
        "цена продажи, сом", max_digits=10, decimal_places=2,
        validators=[MinValueValidator(Decimal("0.00"))],
    )
    low_stock_threshold = models.PositiveIntegerField("порог остатка", default=0)
    is_active = models.BooleanField("активен", default=True)

    class Meta:
        ordering = ["name", "pk"]
        verbose_name = "товар"
        verbose_name_plural = "товары"
        constraints = [models.CheckConstraint(condition=models.Q(sale_price__gte=0), name="price_nonnegative")]

    def __str__(self):
        return f"{self.name} ({self.sku})"
