from decimal import Decimal
import uuid

from django import forms
from django.forms import BaseFormSet, formset_factory

from customers.models import Customer
from inventory.models import Product
from .models import Batch, Order, Payment, Recipe, Supplier


class SupplierForm(forms.ModelForm):
    class Meta:
        model = Supplier
        fields = ["name", "contact"]


class ReceiptForm(forms.Form):
    request_key = forms.UUIDField(widget=forms.HiddenInput(), initial=uuid.uuid4)
    product = forms.ModelChoiceField(Product.objects.filter(is_active=True), label="Товар")
    supplier = forms.ModelChoiceField(Supplier.objects.none(), label="Поставщик")
    quantity = forms.IntegerField(min_value=1, max_value=100000, label="Количество")
    unit_cost = forms.DecimalField(min_value=0, max_digits=10, decimal_places=2, label="Закупочная цена за единицу, сом")
    arrived_on = forms.DateField(label="Дата прихода", widget=forms.DateInput(attrs={"type": "date"}))
    expires_on = forms.DateField(label="Годен до", required=False, widget=forms.DateInput(attrs={"type": "date"}))

    def __init__(self, *args, store, **kwargs):
        super().__init__(*args, **kwargs)
        self.fields["supplier"].queryset = Supplier.objects.filter(store=store)


class StockChangeForm(forms.Form):
    request_key = forms.UUIDField(widget=forms.HiddenInput(), initial=uuid.uuid4)
    action = forms.ChoiceField(choices=[("writeoff", "Списать количество"), ("count", "Зафиксировать фактический остаток")],
                               label="Операция")
    quantity = forms.IntegerField(min_value=0, max_value=100000, label="Количество или фактический остаток")
    reason = forms.CharField(max_length=250, label="Причина")


class RecipeForm(forms.ModelForm):
    class Meta:
        model = Recipe
        fields = ["name", "price"]


class RecipeLine(forms.Form):
    product = forms.ModelChoiceField(Product.objects.filter(is_active=True), label="Компонент")
    quantity = forms.IntegerField(min_value=1, max_value=1000, label="Количество")


class RecipeLines(BaseFormSet):
    def clean(self):
        super().clean()
        if any(self.errors):
            return
        products = [f.cleaned_data["product"].pk for f in self.forms if f.cleaned_data and not f.cleaned_data.get("DELETE")]
        if len(products) != len(set(products)):
            raise forms.ValidationError("Каждый компонент укажите один раз.")


RecipeLineSet = formset_factory(RecipeLine, formset=RecipeLines, extra=5, min_num=1,
                                max_num=10, validate_min=True, validate_max=True, absolute_max=12, can_delete=True)


class OrderForm(forms.Form):
    request_key = forms.UUIDField(widget=forms.HiddenInput(), initial=uuid.uuid4)
    customer = forms.ModelChoiceField(Customer.objects.none(), label="Клиент", required=False)
    delivery = forms.ChoiceField(choices=Order.Delivery.choices, label="Получение")
    address = forms.CharField(max_length=250, label="Адрес доставки", required=False)
    due_at = forms.DateTimeField(label="К какому времени", required=False,
                                 widget=forms.DateTimeInput(attrs={"type": "datetime-local"}))
    note = forms.CharField(max_length=300, label="Комментарий к заказу", required=False)

    def __init__(self, *args, store, **kwargs):
        super().__init__(*args, **kwargs)
        self.fields["customer"].queryset = Customer.objects.filter(store=store).order_by("name")
        self.fields["customer"].label_from_instance = lambda c: f"{c.name} · {c.phone}"


class OrderLineForm(forms.Form):
    product = forms.ModelChoiceField(Product.objects.filter(is_active=True), label="Товар", required=False)
    recipe = forms.ModelChoiceField(Recipe.objects.none(), label="Или букет", required=False)
    quantity = forms.IntegerField(min_value=1, max_value=1000, label="Количество")

    def __init__(self, *args, store, **kwargs):
        super().__init__(*args, **kwargs)
        self.fields["recipe"].queryset = Recipe.objects.filter(store=store, active=True)

    def clean(self):
        clean = super().clean()
        if bool(clean.get("product")) == bool(clean.get("recipe")):
            raise forms.ValidationError("Выберите либо товар, либо букет.")
        return clean


OrderLineSet = formset_factory(OrderLineForm, extra=4, min_num=1, max_num=10,
                               validate_min=True, validate_max=True, absolute_max=12)


class PaymentForm(forms.Form):
    request_key = forms.UUIDField(widget=forms.HiddenInput(), initial=uuid.uuid4)
    method = forms.ChoiceField(choices=Payment.Method.choices, label="Способ оплаты")
    amount = forms.DecimalField(min_value=Decimal("0.01"), max_digits=12, decimal_places=2, label="Сумма, сом")
