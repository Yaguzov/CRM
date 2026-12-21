import re

from django.core.exceptions import ValidationError
from django.db import models


def normalize_phone(value: str) -> str:
    """Normalize Kyrgyz national numbers and explicitly international numbers."""
    if not re.fullmatch(r"\+?[0-9 ()\-.]+", value.strip()):
        raise ValidationError("Укажите телефон, например +996 555 123 456.")
    phone = re.sub(r"[ ()\-.]", "", value.strip())
    if phone.startswith("00"):
        phone = "+" + phone[2:]
    elif len(phone) == 10 and phone.startswith("0"):
        phone = "+996" + phone[1:]
    elif len(phone) == 9 and not phone.startswith(("+", "0")):
        phone = "+996" + phone
    elif len(phone) == 12 and phone.startswith("996"):
        phone = "+" + phone
    if not re.fullmatch(r"\+[1-9][0-9]{6,14}", phone) or (
        phone.startswith("+996") and not re.fullmatch(r"\+996[1-9][0-9]{8}", phone)
    ):
        raise ValidationError("Укажите телефон в международном формате или местный номер Кыргызстана.")
    return phone


class Customer(models.Model):
    store = models.ForeignKey("accounts.Store", on_delete=models.PROTECT, related_name="customers")
    name = models.CharField("имя", max_length=120)
    name_search = models.CharField(max_length=360, editable=False)
    phone = models.CharField("телефон", max_length=16)
    notes = models.TextField("заметка", max_length=1000, blank=True)
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        ordering = ("name", "pk")
        constraints = [
            models.UniqueConstraint(fields=("store", "phone"), name="customer_unique_phone_per_store"),
        ]
        verbose_name = "клиент"
        verbose_name_plural = "клиенты"

    def save(self, *args, **kwargs):
        self.name_search = self.name.casefold()
        self.phone = normalize_phone(self.phone)
        if kwargs.get("update_fields") is not None and "name" in kwargs["update_fields"]:
            kwargs["update_fields"] = {*kwargs["update_fields"], "name_search"}
        return super().save(*args, **kwargs)

    def __str__(self):
        return self.name
