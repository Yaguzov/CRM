package kg.flowercrm;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static kg.flowercrm.Database.decimal;
import static kg.flowercrm.Database.id;
import static kg.flowercrm.Inputs.*;
import static kg.flowercrm.CatalogAiPlanner.Intent.*;

@Service
class CatalogAi {
    private final Database db;
    private final Catalog catalog;
    CatalogAi(Database db, Catalog catalog) { this.db=db; this.catalog=catalog; }

    record ProductLine(String name,String sku,String category,BigDecimal price,long available,boolean active) {}
    record Difference(String field,String before,String after) {}
    record Preview(UUID id,String title,List<Difference> changes,Instant expiresAt) {}
    record Answer(String message,List<ProductLine> products,List<String> categories,Preview preview) {}
    record ProductState(Long id,Catalog.Product values,String categoryName) {}
    record CategoryState(Long id,String name) {}
    record Proposal(long actorId,CatalogAiPlanner.Intent intent,Preview preview,ProductState beforeProduct,
                    ProductState afterProduct,CategoryState beforeCategory,CategoryState afterCategory) {}
    record Result(Answer answer,Proposal proposal) {}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Result prepare(long actor,CatalogAiPlanner.Command cmd) {
        if(cmd==null || cmd.intent()==null) return message("Не удалось распознать команду.");
        return switch(cmd.intent()) {
            case UNSUPPORTED -> message("Я работаю только с каталогом: могу найти товар, добавить или изменить один товар либо одну категорию. Удаление, массовые правки, складские движения и заказы недоступны.");
            case FIND_PRODUCTS -> searchProducts(cmd.target());
            case LIST_CATEGORIES -> {
                var items=db.all("select name from categories order by name,id limit 31");
                yield new Result(new Answer(items.isEmpty()?"Категорий пока нет.":items.size()>30?"Первые 30 категорий:":"Категории каталога:",
                    List.of(),items.stream().limit(30).map(r->r.get("name").toString()).toList(),null),null);
            }
            case CREATE_PRODUCT,UPDATE_PRODUCT -> prepareProduct(actor,cmd);
            case CREATE_CATEGORY,RENAME_CATEGORY -> prepareCategory(actor,cmd);
        };
    }

    private Result searchProducts(String target) {
        var rows=catalog.products(target==null?"":target,0,false);
        var result=rows.stream().limit(8).map(row->new ProductLine(
            row.get("name").toString(),row.get("sku").toString(),row.get("category").toString(),
            decimal(row,"price"),id(row,"available"),(Boolean)row.get("active"))).toList();
        return new Result(new Answer(result.isEmpty()?"Не нашла товары. Попробуйте название или артикул."
            :rows.size()>8?"Первые 8 совпадений. Уточните запрос для остальных.":"Товары каталога:",result,List.of(),null),null);
    }

    private Result prepareProduct(long actor,CatalogAiPlanner.Command cmd) {
        boolean create=cmd.intent()==CREATE_PRODUCT;
        ProductState before=create?null:lookupProduct(required(cmd.target(),150,"Укажите название или артикул товара."));
        var original=before==null?null:before.values();
        var name=cmd.name()==null&&!create?original.name():required(cmd.name(),150,"Укажите название нового товара.");
        var sku=cmd.sku()==null&&!create?original.sku():required(cmd.sku(),32,"Укажите артикул нового товара.");
        if(!create && cmd.category()==null && cmd.name()==null && cmd.sku()==null && cmd.unit()==null
             && cmd.price()==null && cmd.threshold()==null && cmd.active()==null)
            return message("Укажите, что изменить: цену, название, артикул, категорию, единицу, порог или статус товара.");
        if(db.first("""
            select id from products where lower(sku)=lower(?) and id<>? limit 1
            """,sku,create?0L:before.id()).isPresent()) throw conflict("Такой артикул уже используется.");
        var category=cmd.category()==null&&!create?new CategoryState(original.categoryId(),before.categoryName())
            :lookupCategory(required(cmd.category(),100,"Укажите существующую категорию для нового товара."));
        var unit=cmd.unit()==null?(create?"stem":original.unit()):choice(cmd.unit(),"stem","piece");
        var price=cmd.price()==null&&!create?original.price():money(cmd.price(),false,true);
        var threshold=cmd.threshold()==null?(create?0:original.threshold()):count(cmd.threshold(),0,1000000);
        var active=cmd.active()==null?(create||original.active()):cmd.active();
        var after=new ProductState(create?null:before.id(),new Catalog.Product(category.id(),name,sku,unit,price,threshold,active),category.name());
        var changes=productChanges(before,after);
        if(changes.isEmpty()) return message("Товар уже имеет такие значения.");
        var preview=new Preview(UUID.randomUUID(),create?"Добавить товар: "+name:"Изменить товар: "+original.name()+" ("+original.sku()+")",
            changes,Instant.now().plus(10,ChronoUnit.MINUTES));
        return proposed(new Proposal(actor,cmd.intent(),preview,before,after,null,null));
    }

    private Result prepareCategory(long actor,CatalogAiPlanner.Command cmd) {
        boolean create=cmd.intent()==CREATE_CATEGORY;
        var before=create?null:lookupCategory(required(cmd.target(),100,"Укажите текущее название категории."));
        var name=required(cmd.name(),100,"Укажите новое название категории.");
        if(before!=null&&before.name().equals(name)) return message("У категории уже такое название.");
        if(db.first("select id from categories where lower(name)=lower(?) and id<>? limit 1",name,create?0L:before.id()).isPresent())
            throw conflict("Категория с таким названием уже есть.");
        var after=new CategoryState(before==null?null:before.id(),name);
        var preview=new Preview(UUID.randomUUID(),create?"Добавить категорию":"Переименовать категорию",
            List.of(new Difference("Название",before==null?null:before.name(),name)),Instant.now().plus(10,ChronoUnit.MINUTES));
        return proposed(new Proposal(actor,cmd.intent(),preview,null,null,before,after));
    }

    @Transactional
    void apply(long actor,Proposal proposal) {
        if(proposal.actorId()!=actor || !proposal.preview().expiresAt().isAfter(Instant.now())) throw expired();
        db.lockShop();
        if(db.first("select id from staff where id=? and enabled and role in ('OWNER','MANAGER')",actor).isEmpty())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Нет доступа.");
        long target;
        switch(proposal.intent()) {
            case CREATE_PRODUCT,UPDATE_PRODUCT -> {
                var after=proposal.afterProduct();
                if(proposal.beforeProduct()!=null&&!proposal.beforeProduct().equals(productById(after.id()).orElse(null)))
                    throw changed();
                var cat=categoryById(after.values().categoryId()).orElseThrow(CatalogAi::changed);
                if(!cat.name().equals(after.categoryName())) throw changed();
                if(db.first("select id from products where lower(sku)=lower(?) and id<>? limit 1",
                    after.values().sku(),after.id()==null?0L:after.id()).isPresent()) throw changed();
                target=catalog.saveProduct(after.id(),after.values());
            }
            case CREATE_CATEGORY,RENAME_CATEGORY -> {
                var after=proposal.afterCategory();
                if(proposal.beforeCategory()!=null&&!proposal.beforeCategory().equals(categoryById(after.id()).orElse(null)))
                    throw changed();
                if(db.first("select id from categories where lower(name)=lower(?) and id<>? limit 1",
                    after.name(),after.id()==null?0L:after.id()).isPresent()) throw changed();
                target=catalog.saveCategory(after.id(),new Catalog.Category(after.name()));
            }
            default -> throw bad("Это действие нельзя выполнить.");
        }
        db.write("insert into catalog_ai_changes(proposal_id,actor_id,action,target_id) values(?,?,?,?)",
            proposal.preview().id(),actor,proposal.intent().name(),target);
    }

    private static List<Difference> productChanges(ProductState before,ProductState after) {
        var b=before==null?null:before.values();
        var a=after.values();
        var rows=new ArrayList<Difference>();
        diff(rows,"Название",b==null?null:b.name(),a.name());
        diff(rows,"Артикул",b==null?null:b.sku(),a.sku());
        diff(rows,"Категория",before==null?null:before.categoryName(),after.categoryName());
        diff(rows,"Единица",b==null?null:unitLabel(b.unit()),unitLabel(a.unit()));
        diff(rows,"Цена",b==null?null:priceLabel(b.price()),priceLabel(a.price()));
        diff(rows,"Порог остатка",b==null?null:b.threshold().toString(),a.threshold().toString());
        diff(rows,"Статус",b==null?null:statusLabel(b.active()),statusLabel(a.active()));
        return List.copyOf(rows);
    }

    private static void diff(List<Difference> rows,String field,String from,String to) {
        if(!Objects.equals(from,to)) rows.add(new Difference(field,from,to));
    }
    private static String unitLabel(String value) { return value.equals("stem")?"Стебель":"Штука"; }
    private static String statusLabel(boolean active) { return active?"Активен":"Скрыт"; }
    private static String priceLabel(BigDecimal n) { return n.stripTrailingZeros().toPlainString()+" сом"; }

    private static final String PRODUCT = """
        select p.id,p.name,p.sku,p.category_id,p.unit,p.price,p.threshold,p.active,c.name category
        from products p join categories c on c.id=p.category_id
        """;
    private static ProductState product(Map<String,Object> row) {
        return new ProductState(id(row,"id"),new Catalog.Product(id(row,"category_id"),row.get("name").toString(),row.get("sku").toString(),
            row.get("unit").toString(),decimal(row,"price"),(int)id(row,"threshold"),(Boolean)row.get("active")),row.get("category").toString());
    }
    private Optional<ProductState> productById(long id) { return db.first(PRODUCT+" where p.id=?",id).map(CatalogAi::product); }

    private ProductState lookupProduct(String term) {
        var number=explicitId(term);
        if(number!=null) return productById(number).orElseThrow(()->bad("Товар не найден."));
        var rows=db.all(PRODUCT+" where lower(p.sku)=lower(?) or lower(p.name)=lower(?) limit 2",term,term);
        if(rows.isEmpty()) throw bad("Товар не найден. Укажите точный артикул или сначала найдите его в каталоге.");
        if(rows.size()>1) throw bad("Нашлось несколько товаров. Укажите уникальный артикул или #ID.");
        return product(rows.get(0));
    }

    private static CategoryState category(Map<String,Object> row) { return new CategoryState(id(row,"id"),row.get("name").toString()); }
    private Optional<CategoryState> categoryById(long id) {
        return db.first("select id,name from categories where id=?",id).map(CatalogAi::category);
    }
    private CategoryState lookupCategory(String term) {
        var number=explicitId(term);
        if(number!=null) return categoryById(number).orElseThrow(()->bad("Категория не найдена."));
        var rows=db.all("select id,name from categories where lower(name)=lower(?) limit 2",term);
        if(rows.isEmpty()) throw bad("Категория не найдена. Укажите точное название существующей категории.");
        if(rows.size()>1) throw bad("Нашлось несколько категорий. Введите точное название с #ID.");
        return category(rows.get(0));
    }
    private static Long explicitId(String term) {
        if(!term.matches("#[0-9]{1,19}")) return null;
        try { return Long.valueOf(term.substring(1)); } catch(NumberFormatException e){throw bad("Некорректный #ID.");}
    }
    static ResponseStatusException expired() { return conflict("Предпросмотр уже закрыт или истёк. Отправьте команду ещё раз."); }
    private static ResponseStatusException changed() { return conflict("Данные изменились после предпросмотра. Повторите команду, чтобы увидеть актуальные значения."); }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT,message); }
    private static Result message(String message) { return new Result(new Answer(message,List.of(),List.of(),null),null); }
    private static Result proposed(Proposal proposal) {
        return new Result(new Answer("Проверьте изменения перед применением.",List.of(),List.of(),proposal.preview()),proposal);
    }
}
