from django.urls import path
from . import views

app_name = "operations"
urlpatterns = [
    path("stock/", views.stock, name="stock"),
    path("stock/suppliers/new/", views.supplier, name="supplier"),
    path("stock/receipts/new/", views.receipt, name="receipt"),
    path("stock/batches/<int:pk>/change/", views.stock_change, name="stock_change"),
    path("sales/", views.sales, name="sales"),
    path("sales/recipes/new/", views.recipes, name="recipe"),
    path("sales/recipes/<int:pk>/", views.recipes, name="recipe_edit"),
    path("sales/new/", views.order_new, name="order_new"),
    path("sales/<int:pk>/", views.order_view, name="order"),
    path("sales/<int:pk>/<str:action>/", views.order_action, name="order_action"),
    path("report/", views.report, name="report"),
]
