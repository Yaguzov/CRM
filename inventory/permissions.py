from rest_framework.permissions import BasePermission


class ShopStaff(BasePermission):
    def has_permission(self, request, view):
        return bool(request.user.is_authenticated and request.user.can_use_catalog)
