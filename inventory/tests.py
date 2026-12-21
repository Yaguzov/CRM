from decimal import Decimal
from io import StringIO

from django.contrib.auth.models import Group
from django.core.management import call_command
from django.db import IntegrityError, transaction
from django.test import TestCase
from django.urls import reverse

from accounts.models import Store, User

from .models import Category, Product


class CatalogTest(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.store = Store.objects.create(name="Цветочная")
        cls.flowers = Category.objects.create(name="Цветы")
        cls.packaging = Category.objects.create(name="Упаковка")
        cls.rose = Product.objects.create(
            name="Красная роза", sku="R-01", category=cls.flowers, sale_price=Decimal("180.50"),
        )
        cls.paper = Product.objects.create(
            name="Бумага", sku="P-01", category=cls.packaging,
            sale_price=Decimal("60"), unit=Product.Unit.PIECE,
        )
        cls.hidden = Product.objects.create(
            name="Старый товар", sku="OLD", category=cls.flowers, sale_price=0, is_active=False,
        )
        cls.employee = User.objects.create_user(username="flower", password="Dahlia-Lemon-125", store=cls.store)
        cls.other = User.objects.create_user(username="other")

    def test_guest_cannot_view_catalog_or_api(self):
        self.assertRedirects(self.client.get(reverse("catalog")), "/login/?next=/")
        self.assertEqual(self.client.get(reverse("product-list")).status_code, 403)

    def test_unassigned_user_cannot_view_catalog_or_api(self):
        self.client.force_login(self.other)
        self.assertEqual(self.client.get(reverse("catalog")).status_code, 403)
        self.assertEqual(self.client.get(reverse("category-list")).status_code, 403)

    def test_employee_can_log_in_search_and_log_out(self):
        login = self.client.post(reverse("login"), {"username": "flower", "password": "Dahlia-Lemon-125"})
        self.assertRedirects(login, "/")
        response = self.client.get(reverse("catalog"), {"q": "R-01", "category": self.flowers.pk})
        self.assertContains(response, self.rose.name)
        self.assertNotContains(response, self.paper.name)
        self.assertNotContains(response, self.hidden.name)
        self.assertEqual(self.client.get(reverse("logout")).status_code, 405)
        self.assertRedirects(self.client.post(reverse("logout")), "/login/")

    def test_invalid_category_yields_empty_results(self):
        self.client.force_login(self.employee)
        response = self.client.get(reverse("catalog"), {"category": "999999999999999999999"})
        self.assertContains(response, "Нет товаров")

    def test_employee_api_lists_active_products_and_exact_prices(self):
        self.client.force_login(self.employee)
        results = self.client.get(reverse("product-list")).json()["results"]
        self.assertEqual({row["sku"] for row in results}, {"R-01", "P-01"})
        self.assertEqual(next(row["sale_price"] for row in results if row["sku"] == "R-01"), "180.50")
        self.assertEqual(self.client.get(reverse("product-detail", args=[self.hidden.pk])).status_code, 404)
        self.assertEqual(self.client.post(reverse("product-list"), {}).status_code, 405)

    def test_database_rejects_second_store(self):
        with self.assertRaises(IntegrityError), transaction.atomic():
            Store.objects.create(id=2, name="Второй магазин")

    def test_database_rejects_negative_price(self):
        with self.assertRaises(IntegrityError), transaction.atomic():
            Product.objects.filter(pk=self.rose.pk).update(sale_price=Decimal("-1.00"))

    def test_setup_repeat_and_manager_cannot_manage_users(self):
        for name in ("Первый запуск", "Не заменять существующий магазин"):
            call_command("setup_store", name=name, stdout=StringIO())
        self.store.refresh_from_db()
        self.assertEqual(self.store.name, "Цветочная")
        self.employee.is_staff = True
        self.employee.save(update_fields=["is_staff"])
        self.employee.groups.add(Group.objects.get(name="Менеджер каталога"))
        self.client.force_login(self.employee)
        self.assertEqual(self.client.get(reverse("admin:inventory_product_add")).status_code, 200)
        self.assertEqual(self.client.get(reverse("admin:accounts_user_changelist")).status_code, 403)

    def test_unassigned_staff_cannot_use_admin(self):
        self.other.is_staff = True
        self.other.save(update_fields=["is_staff"])
        self.client.force_login(self.other)
        self.assertRedirects(self.client.get("/admin/"), "/admin/login/?next=/admin/")
