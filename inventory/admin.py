from django.contrib import admin

from .models import Category, Product


@admin.register(Category)
class CategoryAdmin(admin.ModelAdmin):
    search_fields = ("name",)


@admin.register(Product)
class ProductAdmin(admin.ModelAdmin):
    list_display = ("name", "sku", "category", "sale_price", "unit", "is_active")
    list_filter = ("category", "is_active", "unit")
    list_select_related = ("category",)
    search_fields = ("name", "sku")
