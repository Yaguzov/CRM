from django.contrib.auth.models import Group, Permission
from django.core.management.base import BaseCommand
from django.db import transaction

from accounts.models import Store


class Command(BaseCommand):
    help = "Создаёт магазин и группы сотрудников. Не создаёт аккаунты и пароли."

    def add_arguments(self, parser):
        parser.add_argument("--name", required=True, help="Название магазина")

    @transaction.atomic
    def handle(self, *args, **options):
        store, _ = Store.objects.get_or_create(pk=1, defaults={"name": options["name"]})
        manager, _ = Group.objects.get_or_create(name="Менеджер каталога")
        manager.permissions.add(*Permission.objects.filter(
            content_type__app_label="inventory",
            codename__in=(
                "add_category", "view_category", "change_category",
                "add_product", "view_product", "change_product",
            ),
        ))
        self.stdout.write(self.style.SUCCESS(f"Магазин: {store.name}. Группа: {manager.name}."))
