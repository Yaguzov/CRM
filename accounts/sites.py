from django.contrib.admin import AdminSite


class ShopAdminSite(AdminSite):
    def has_permission(self, request):
        return super().has_permission(request) and request.user.can_use_catalog
