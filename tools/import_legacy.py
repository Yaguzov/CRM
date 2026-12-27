"""Copy operational data from a stopped Flower CRM v0.2 into an empty v0.3."""
import argparse
import os
import sqlite3
from pathlib import Path

import psycopg
from psycopg import sql

# Source schemas are fixed by v0.2, not supplied by the operator.
TABLES = [
    ("inventory_category", "categories", "id name", "id name"),
    ("inventory_product", "products", "id category_id name sku unit sale_price low_stock_threshold is_active",
     "id category_id name sku unit price threshold active"),
    ("customers_customer", "customers", "id name phone notes created_at", "id name phone notes created_at"),
    ("operations_supplier", "suppliers", "id name contact", "id name contact"),
    ("operations_batch", "batches", "id product_id supplier_id arrived_on expires_on received available unit_cost request_key created_at",
     "id product_id supplier_id arrived_on expires_on received available unit_cost request_key created_at"),
    ("operations_recipe", "recipes", "id name price active", "id name price active"),
    ("operations_component", "components", "recipe_id product_id quantity", "recipe_id product_id quantity"),
    ("operations_order", "shop_orders", "id customer_id actor_id status delivery address due_at note total cost created_at completed_at cancelled_at request_key",
     "id customer_id actor_id status delivery address due_at note total cost created_at completed_at cancelled_at request_key"),
    ("operations_orderline", "order_lines", "id order_id name quantity unit_price", "id order_id name quantity unit_price"),
    ("operations_movement", "movements", "id batch_id order_id actor_id kind quantity reason request_key created_at",
     "id batch_id order_id actor_id kind quantity reason request_key created_at"),
    ("operations_payment", "payments", "id order_id actor_id method amount refunded_at request_key created_at",
     "id order_id actor_id method amount refunded_at request_key created_at"),
]
BOOLEAN = {"active"}
UUID = {"request_key"}
DATETIME = {"created_at", "due_at", "completed_at", "cancelled_at", "refunded_at"}
DATE = {"arrived_on", "expires_on"}
DECIMAL = {"price", "cost", "total", "amount", "unit_price", "unit_cost"}


def adapt(value, key):
    if value is None:
        return value
    if key in BOOLEAN:
        return bool(value)
    if key in DATETIME and isinstance(value, str):
        from datetime import datetime, timezone
        value = datetime.fromisoformat(value)
        return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value
    if key in DATE and isinstance(value, str):
        from datetime import date
        return date.fromisoformat(value)
    if key in UUID and isinstance(value, str):
        from uuid import UUID as ParsedUUID
        return ParsedUUID(value)
    if key in DECIMAL:
        from decimal import Decimal
        return Decimal(str(value))
    return value


def insert_one(target, table, fields, values):
    spec = sql.SQL("insert into {} ({}) values ({})").format(
        sql.Identifier(table),
        sql.SQL(",").join(map(sql.Identifier, fields)),
        sql.SQL(",").join(sql.Placeholder() for _ in fields),
    )
    target.execute(spec, [adapt(value, key) for key, value in zip(fields, values, strict=True)])


def migrate(source, target):
    with target.transaction():
        target.execute("select id from shops where id=1 for update")
        names = ["staff", *(table for _, table, _, _ in TABLES)]
        for table in names:
            statement = sql.SQL("select 1 from {} limit 1").format(sql.Identifier(table))
            if target.execute(statement).fetchone():
                raise SystemExit("The destination must be empty except for the default shop. No rows were committed.")
        shops = source.execute("select id,name from accounts_store").fetchall()
        if len(shops) > 1 or (shops and shops[0][0] != 1):
            raise SystemExit("Only a single legacy shop with id=1 is supported.")
        if shops:
            target.execute("update shops set name=%s where id=1", (shops[0][1],))
        managers = {r[0] for r in source.execute(
            "select assoc.user_id from accounts_user_groups assoc join auth_group g on g.id=assoc.group_id where g.name='Менеджер каталога'"
        )}
        for uid, user, owner, store in source.execute("select id,username,is_superuser,store_id from accounts_user"):
            role = "OWNER" if owner else "MANAGER" if store == 1 and uid in managers else "EMPLOYEE"
            insert_one(target, "staff", ["id", "username", "role", "password_hash", "enabled"], [uid, user, role, "disabled-import", False])
        for source_table, target_table, source_fields, target_fields in TABLES:
            fields = target_fields.split()
            for row in source.execute(f"select {','.join(source_fields.split())} from {source_table}"):
                insert_one(target, target_table, fields, row)
            if "id" in fields:
                target.execute("select setval(pg_get_serial_sequence(%s,'id'),coalesce(max(id),1),max(id) is not null) from "
                               + sql.Identifier(target_table).as_string(target), (target_table,))
        target.execute("select setval(pg_get_serial_sequence('staff','id'),coalesce(max(id),1),max(id) is not null) from staff")
        return {table: target.execute(sql.SQL("select count(*) from {}").format(sql.Identifier(table))).fetchone()[0] for table in names}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sqlite", type=Path, help="Legacy SQLite snapshot. Otherwise set CRM_LEGACY_PG_DSN.")
    args = parser.parse_args()
    with psycopg.connect(os.environ["CRM_IMPORT_PG_DSN"], autocommit=True) as target:
        if args.sqlite:
            with sqlite3.connect(args.sqlite.absolute().as_uri() + "?mode=ro", uri=True) as source:
                source.execute("begin")
                totals = migrate(source, target)
        else:
            with psycopg.connect(os.environ["CRM_LEGACY_PG_DSN"]) as source:
                source.execute("set transaction isolation level repeatable read read only")
                totals = migrate(source, target)
    print("Imported row counts:", totals)
    print("Legacy credential hashes were not copied. Imported accounts are disabled.")


if __name__ == "__main__":
    main()
