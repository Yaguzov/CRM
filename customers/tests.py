from django.contrib.auth import get_user_model
from django.core.exceptions import ValidationError
from django.db import IntegrityError, transaction
from django.test import TestCase
from django.urls import reverse

from accounts.models import Store

from .models import Customer, normalize_phone


class CustomerPhoneTests(TestCase):
    def test_normalizes_local_and_international_numbers(self):
        for raw in ["0555 123 456", "555-123-456", "996555123456", "00996 555 123 456", "+996 (555) 123-456"]:
            with self.subTest(raw=raw):
                self.assertEqual(normalize_phone(raw), "+996555123456")
        self.assertEqual(normalize_phone("+1 (202) 555-0141"), "+12025550141")

    def test_rejects_invalid_input(self):
        for raw in ["", "555-hello", "1234", "+996 555 123 45", "++996555123456"]:
            with self.subTest(raw=raw), self.assertRaises(ValidationError):
                normalize_phone(raw)


class CustomerViewsTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.store = Store.objects.create(name="Тестовый магазин")
        cls.employee = get_user_model().objects.create_user(username="employee", store=cls.store)
        cls.unassigned = get_user_model().objects.create_user(username="unassigned")
        cls.owner = get_user_model().objects.create_superuser(
            username="owner", email="owner@example.test", password="not-a-production-password"
        )
        cls.customer = Customer.objects.create(
            store=cls.store, name="Айжан Тестовая", phone="+996555123456"
        )
        cls.other_customer = Customer.objects.create(
            store=cls.store, name="Борис Пример", phone="+12025550141"
        )

    def test_authentication_and_store_attachment_required(self):
        urls = [reverse("customers:list"), reverse("customers:create"),
                reverse("customers:detail", args=[self.customer.pk]),
                reverse("customers:edit", args=[self.customer.pk])]
        for url in urls:
            self.assertRedirects(self.client.get(url), f"{reverse('login')}?next={url}")
        self.client.force_login(self.unassigned)
        for url in urls:
            self.assertEqual(self.client.get(url).status_code, 403)
        self.assertEqual(self.client.post(urls[-1], {"name": "Нет доступа"}).status_code, 403)

    def test_owner_can_use_single_store(self):
        self.client.force_login(self.owner)
        self.assertContains(self.client.get(reverse("customers:list")), "Айжан Тестовая")

    def test_search_by_cyrillic_name_and_formatted_phone(self):
        self.client.force_login(self.employee)
        for query in ["айжан", "ТЕСТОВАЯ", "0555 123 456", "(555) 123-456"]:
            with self.subTest(query=query):
                response = self.client.get(reverse("customers:list"), {"q": query})
                self.assertContains(response, self.customer.name)
                self.assertNotContains(response, self.other_customer.name)

    def test_create_normalizes_phone_and_uses_server_selected_store(self):
        self.client.force_login(self.employee)
        response = self.client.post(reverse("customers:create"), {
            "name": "Новый клиент",
            "phone": "0700 111 222",
            "notes": "<script>bad()</script>",
            "store": 999,
        })
        result = Customer.objects.get(phone="+996700111222")
        self.assertEqual(result.store_id, self.store.pk)
        self.assertRedirects(response, reverse("customers:detail", args=[result.pk]))
        self.assertNotContains(self.client.get(response.url), "<script>bad()</script>")

    def test_form_rejects_duplicate_and_database_enforces_it(self):
        self.client.force_login(self.employee)
        response = self.client.post(reverse("customers:create"), {
            "name": "Повтор", "phone": "0555 123 456", "notes": ""
        })
        self.assertContains(response, "Клиент с таким телефоном уже есть.")
        self.assertEqual(Customer.objects.count(), 2)
        with self.assertRaises(IntegrityError), transaction.atomic():
            Customer.objects.create(store=self.store, name="Повтор", phone="0555 123 456")

    def test_edit_preserves_phone_and_updates_search(self):
        self.client.force_login(self.employee)
        response = self.client.post(reverse("customers:edit", args=[self.customer.pk]), {
            "name": "Новое имя", "phone": "0555 123 456", "notes": "Тест"
        })
        self.assertRedirects(response, reverse("customers:detail", args=[self.customer.pk]))
        self.assertContains(self.client.get(reverse("customers:list"), {"q": "НОВОЕ"}), "Новое имя")
        self.assertEqual(self.client.get(reverse("customers:detail", args=[987654])).status_code, 404)
