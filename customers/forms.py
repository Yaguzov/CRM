from django import forms

from .models import Customer, normalize_phone

DUPLICATE_PHONE = "Клиент с таким телефоном уже есть."


class CustomerForm(forms.ModelForm):
    # The displayed number may include spaces, parentheses, and a local prefix.
    phone = forms.CharField(
        label="Телефон",
        max_length=40,
        widget=forms.TextInput(attrs={"type": "tel", "autocomplete": "tel"}),
        help_text="Например, +996 555 123 456.",
    )

    class Meta:
        model = Customer
        fields = ("name", "phone", "notes")
        widgets = {"notes": forms.Textarea(attrs={"rows": 4})}

    def __init__(self, *args, store, **kwargs):
        super().__init__(*args, **kwargs)
        self.store = store

    def clean_phone(self):
        value = normalize_phone(self.cleaned_data["phone"])
        if self.duplicate_phone(value):
            raise forms.ValidationError(DUPLICATE_PHONE)
        return value

    def duplicate_phone(self, value):
        return (
            Customer.objects.filter(store=self.store, phone=value)
            .exclude(pk=self.instance.pk)
            .exists()
        )
