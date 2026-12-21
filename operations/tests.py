import uuid
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier
from unittest import skipUnless
from datetime import timedelta
from decimal import Decimal

from django.contrib.auth import get_user_model
from django.core.exceptions import ValidationError
from django.db import close_old_connections, connection
from django.test import TestCase, TransactionTestCase
from django.urls import reverse
from django.utils import timezone

from accounts.models import Store
from customers.models import Customer
from inventory.models import Category, Product
from .models import Batch, Component, Movement, Order, Payment, Recipe, Supplier
from .services import change_order, receive, reconcile, reserve_order, write_off


class ShopOperationsTest(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.store = Store.objects.create(name="Учебный магазин")
        cls.admin = get_user_model().objects.create_superuser("owner", password="test-only-owner")
        cls.employee = get_user_model().objects.create_user("staff", password="test-only-staff", store=cls.store)
        cls.outsider = get_user_model().objects.create_user("outsider")
        cls.supplier = Supplier.objects.create(store=cls.store, name="Демо-поставщик")
        category = Category.objects.create(name="Цветы")
        cls.rose = Product.objects.create(category=category, name="Роза", sku="TEST-R", sale_price=100)
        cls.paper = Product.objects.create(category=category, name="Бумага", sku="TEST-P", sale_price=20)
        cls.recipe = Recipe.objects.create(store=cls.store, name="Букет роз", price=370)
        Component.objects.create(recipe=cls.recipe, product=cls.rose, quantity=3)
        Component.objects.create(recipe=cls.recipe, product=cls.paper, quantity=1)
        cls.customer = Customer.objects.create(store=cls.store, name="Учебный клиент", phone="+996700000000")

    def receive(self, product=None, quantity=10, cost=40, expires=None, arrival=None):
        return receive(self.store, self.admin, product=product or self.rose, supplier=self.supplier,
                       quantity=quantity, unit_cost=Decimal(cost), arrived_on=arrival or timezone.localdate(),
                       expires_on=expires)

    def order(self, *, recipe=None, qty=1, **kwargs):
        return reserve_order(self.store, self.employee,
                             [{"product": self.rose if recipe is None else None, "recipe": recipe, "quantity": qty}],
                             **kwargs)

    def test_receipt_writeoff_and_count(self):
        batch = self.receive()
        write_off(self.store, self.admin, batch, 3, "Увяли")
        reconcile(self.store, self.admin, batch, 6, "Пересчёт")
        batch.refresh_from_db()
        self.assertEqual(batch.available, 6)
        self.assertEqual(sum(batch.movements.values_list("quantity", flat=True)), 6)
        with self.assertRaises(ValidationError):
            reconcile(self.store, self.admin, batch, 8, "Пересчёт")
        with self.assertRaises(ValidationError):
            write_off(self.store, self.admin, batch, 7, "Увяли")

    def test_recipe_reserves_earliest_expiry_and_keeps_cost_snapshot(self):
        today = timezone.localdate()
        first = self.receive(cost=30, expires=today + timedelta(days=2))
        later = self.receive(cost=50, expires=today + timedelta(days=5))
        self.receive(self.paper, cost=10)
        order = self.order(recipe=self.recipe, qty=2)
        self.assertEqual(order.total, Decimal(740))
        self.assertEqual(order.cost, Decimal(200))
        first.refresh_from_db()
        later.refresh_from_db()
        self.assertEqual((first.available, later.available), (4, 10))
        self.recipe.price = 500
        self.recipe.save()
        self.assertEqual(order.lines.get().unit_price, Decimal(370))

    def test_short_stock_rolls_back_whole_bouquet(self):
        batch = self.receive()
        with self.assertRaises(ValidationError):
            self.order(recipe=self.recipe)
        batch.refresh_from_db()
        self.assertEqual(batch.available, 10)
        self.assertFalse(Order.objects.exists())
        self.assertFalse(Movement.objects.filter(kind=Movement.Kind.RESERVE).exists())

    def test_preorder_does_not_reserve_batch_that_expires_before_pickup(self):
        batch = self.receive(expires=timezone.localdate())
        with self.assertRaises(ValidationError):
            self.order(due_at=timezone.now() + timedelta(days=2))
        batch.refresh_from_db()
        self.assertEqual(batch.available, 10)

    def test_quick_cash_sale(self):
        self.receive()
        order = self.order()
        result = change_order(self.store, self.employee, order.pk, "cash_sale")
        self.assertEqual(result.status, Order.Status.COMPLETED)
        self.assertEqual(order.payments.get().method, Payment.Method.CASH)
        with self.assertRaises(ValidationError):
            change_order(self.store, self.employee, order.pk, "cash_sale")
        self.assertEqual(order.payments.count(), 1)

    def test_retry_does_not_record_order_or_partial_payment_twice(self):
        self.receive()
        key = uuid.uuid4()
        order = self.order(request_key=key)
        self.assertEqual(self.order(request_key=key).pk, order.pk)
        pay_key = uuid.uuid4()
        for _ in range(2):
            change_order(self.store, self.employee, order.pk, "pay", method="card", amount=Decimal(25),
                         request_key=pay_key)
        self.assertEqual(order.payments.count(), 1)
        with self.assertRaises(ValidationError):
            change_order(self.store, self.employee, order.pk, "pay", method="card", amount=Decimal(76))

    def test_cancel_requires_current_refund_and_returns_reservations(self):
        batch = self.receive()
        order = self.order(qty=2)
        change_order(self.store, self.employee, order.pk, "pay", method="transfer", amount=Decimal(80))
        with self.assertRaises(ValidationError):
            change_order(self.store, self.employee, order.pk, "cancel", refunded=True, expected_refund=Decimal(50))
        result = change_order(self.store, self.employee, order.pk, "cancel", refunded=True, expected_refund=Decimal(80))
        batch.refresh_from_db()
        self.assertEqual(result.status, Order.Status.CANCELLED)
        self.assertEqual(batch.available, 10)
        self.assertIsNotNone(order.payments.get().refunded_at)

    def test_browser_workflow_and_role_rules(self):
        self.client.force_login(self.outsider)
        self.assertEqual(self.client.get("/stock/").status_code, 403)
        self.client.force_login(self.employee)
        self.assertEqual(self.client.get("/report/").status_code, 403)
        self.assertEqual(self.client.get("/stock/receipts/new/").status_code, 403)
        self.assertEqual(self.client.get("/sales/new/").status_code, 200)
        self.client.force_login(self.admin)
        response = self.client.post("/stock/receipts/new/", {
            "product": self.rose.pk, "supplier": self.supplier.pk, "quantity": 9,
            "request_key": str(uuid.uuid4()), "unit_cost": 40, "arrived_on": timezone.localdate().isoformat(),
        }, follow=True)
        self.assertContains(response, "Приход записан")
        self.assertTrue(Batch.objects.filter(product=self.rose, available=9).exists())
        self.client.force_login(self.employee)
        response = self.client.post("/sales/new/", {
            "request_key": str(uuid.uuid4()), "delivery": "pickup", "customer": self.customer.pk,
            "form-TOTAL_FORMS": 1, "form-INITIAL_FORMS": 0,
            "form-0-product": self.rose.pk, "form-0-quantity": 1,
        }, follow=True)
        self.assertContains(response, "Позиции зарезервированы")
        order = Order.objects.get()
        self.assertContains(response, self.customer.name)
        response = self.client.post(reverse("operations:order_action", args=[order.pk, "cash_sale"]), follow=True)
        self.assertContains(response, "продажа завершена")
        self.client.force_login(self.admin)
        self.assertContains(self.client.get("/report/"), "100")
        self.assertContains(self.client.get("/customers/"), self.customer.name)


@skipUnless(connection.vendor == "postgresql", "Requires PostgreSQL row locks")
class PostgresConcurrencyTest(TransactionTestCase):
    def test_two_clerks_cannot_reserve_one_remaining_unit_twice(self):
        store = Store.objects.create(name="Учебный магазин")
        user = get_user_model().objects.create_user("concurrent-staff", store=store)
        category = Category.objects.create(name="Цветы")
        product = Product.objects.create(category=category, name="Тестовая роза", sku="LOCK-R", sale_price=100)
        supplier = Supplier.objects.create(store=store, name="Учебный поставщик")
        batch = receive(store, user, product=product, supplier=supplier, quantity=1,
                        unit_cost=Decimal(25), arrived_on=timezone.localdate())
        gate = Barrier(2)
        def attempt():
            close_old_connections()
            gate.wait(timeout=5)
            try:
                reserve_order(store, user, [{"product": product, "recipe": None, "quantity": 1}])
                return "created"
            except ValidationError:
                return "unavailable"
            finally:
                close_old_connections()
        with ThreadPoolExecutor(max_workers=2) as pool:
            outcomes = [pool.submit(attempt), pool.submit(attempt)]
            self.assertCountEqual([f.result(timeout=10) for f in outcomes], ["created", "unavailable"])
        batch.refresh_from_db()
        self.assertEqual(batch.available, 0)
        self.assertEqual(Order.objects.count(), 1)
