from django.contrib.auth.models import AbstractUser
from django.db import models


class Store(models.Model):
    """One store now; employee ownership has an explicit foreign key."""

    id = models.PositiveSmallIntegerField(primary_key=True, default=1, editable=False)
    name = models.CharField("название", max_length=120)
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        verbose_name = "магазин"
        verbose_name_plural = "магазин"
        constraints = [models.CheckConstraint(condition=models.Q(id=1), name="one_store_only")]

    def __str__(self):
        return self.name


class User(AbstractUser):
    store = models.ForeignKey(
        Store, on_delete=models.PROTECT, related_name="employees",
        null=True, blank=True, verbose_name="магазин",
    )

    @property
    def can_use_catalog(self):
        return self.is_active and (self.is_superuser or self.store_id is not None)

    @property
    def can_manage_shop(self):
        return self.can_use_catalog and (self.is_superuser or self.groups.filter(name="Менеджер каталога").exists())
