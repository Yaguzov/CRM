from django.contrib import admin
from django.contrib.auth.admin import UserAdmin

from .models import Store, User


@admin.register(User)
class EmployeeAdmin(UserAdmin):
    fieldsets = (*UserAdmin.fieldsets, ("Магазин", {"fields": ("store",)}))
    add_fieldsets = (*UserAdmin.add_fieldsets, ("Магазин", {"fields": ("store",)}))


@admin.register(Store)
class StoreAdmin(admin.ModelAdmin):
    fields = ("name",)

    def has_add_permission(self, request):
        return super().has_add_permission(request) and not Store.objects.exists()

    def has_delete_permission(self, request, obj=None):
        return False


admin.site.site_header = "Flower CRM · управление"
