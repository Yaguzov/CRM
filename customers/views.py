import re

from django.contrib import messages
from django.contrib.auth.decorators import login_required
from django.core.exceptions import PermissionDenied
from django.core.paginator import Paginator
from django.db import IntegrityError, transaction
from django.db.models import Q
from django.shortcuts import get_object_or_404, redirect, render
from django.views.decorators.http import require_safe, require_http_methods

from accounts.models import Store

from .forms import CustomerForm, DUPLICATE_PHONE
from .models import Customer


def current_store(user):
    if not user.is_active:
        raise PermissionDenied
    if user.store_id:
        return user.store
    if user.is_superuser:
        return get_object_or_404(Store, pk=1)
    raise PermissionDenied


@login_required
@require_safe
def customer_list(request):
    customers = Customer.objects.filter(store=current_store(request.user))
    search = request.GET.get("q", "").strip()[:120]
    if search:
        terms = Q(name_search__contains=search.casefold())
        if re.fullmatch(r"[+0-9 ().\-]+", search):
            digits = re.sub(r"[^0-9]", "", search)
            if digits.startswith("00996"):
                digits = digits[2:]
            elif len(digits) == 10 and digits.startswith("0"):
                digits = digits[1:]
            if digits:
                terms |= Q(phone__contains=digits)
        customers = customers.filter(terms)
    return render(request, "customers/list.html", {
        "page_obj": Paginator(customers, 25).get_page(request.GET.get("page")),
        "search": search,
    })


@login_required
@require_safe
def customer_detail(request, pk):
    store = current_store(request.user)
    customer = get_object_or_404(Customer, store=store, pk=pk)
    # Sales supplies Customer.orders after the optional sales app is installed.
    orders = getattr(customer, "orders", None)
    return render(request, "customers/detail.html", {
        "customer": customer,
        "recent_orders": orders.order_by("-pk")[:10] if orders is not None else (),
        "has_sales": orders is not None,
    })


@login_required
@require_http_methods(["GET", "HEAD", "POST"])
def customer_form(request, pk=None):
    store = current_store(request.user)
    customer = get_object_or_404(Customer, store=store, pk=pk) if pk is not None else Customer(store=store)
    form = CustomerForm(request.POST if request.method == "POST" else None, instance=customer, store=store)
    if request.method == "POST" and form.is_valid():
        try:
            with transaction.atomic():
                customer = form.save()
        except IntegrityError:
            if not form.duplicate_phone(form.cleaned_data["phone"]):
                raise
            form.add_error("phone", DUPLICATE_PHONE)
        else:
            messages.success(request, "Клиент сохранён.")
            return redirect("customers:detail", pk=customer.pk)
    return render(request, "customers/form.html", {"form": form, "customer": customer})
