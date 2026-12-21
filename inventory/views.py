from django.contrib.auth.decorators import login_required
from django.core.exceptions import PermissionDenied
from django.core.paginator import Paginator
from django.db.models import Q
from django.shortcuts import render
from rest_framework.viewsets import ReadOnlyModelViewSet

from .models import Category, Product
from .serializers import CategorySerializer, ProductSerializer


@login_required
def catalog(request):
    if not request.user.can_use_catalog:
        raise PermissionDenied
    search = request.GET.get("q", "").strip()[:100]
    category = request.GET.get("category", "")
    products = Product.objects.filter(is_active=True).select_related("category")
    if search:
        products = products.filter(Q(name__icontains=search) | Q(sku__icontains=search))
    if category:
        if len(category) <= 18 and category.isascii() and category.isdecimal():
            products = products.filter(category_id=int(category))
        else:
            products = products.none()
    return render(request, "inventory/catalog.html", {
        "categories": Category.objects.all(),
        "page_obj": Paginator(products, 25).get_page(request.GET.get("page")),
        "search": search, "selected_category": category,
    })


class CategoryViewSet(ReadOnlyModelViewSet):
    queryset = Category.objects.all()
    serializer_class = CategorySerializer


class ProductViewSet(ReadOnlyModelViewSet):
    queryset = Product.objects.filter(is_active=True).select_related("category")
    serializer_class = ProductSerializer
