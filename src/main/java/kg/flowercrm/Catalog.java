package kg.flowercrm;

import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static kg.flowercrm.Inputs.*;

@Service
class Catalog {
    private final Database db;
    Catalog(Database db) { this.db=db; }

    record Category(String name) {}
    record Product(Long categoryId,String name,String sku,String unit,BigDecimal price,Integer threshold,boolean active) {}
    record Customer(String name,String phone,String notes) {}
    record Supplier(String name,String contact) {}
    record Component(Long productId,Integer quantity) {}
    record Recipe(String name,BigDecimal price,boolean active,List<Component> components) {}

    List<Map<String,Object>> categories() { return db.all("select id,name from categories order by name,id"); }

    List<Map<String,Object>> products(String q,int page,boolean active) {
        return db.all("""
            select p.*,c.name category,coalesce((select sum(b.available) from batches b where b.product_id=p.id and
              b.available>0 and (b.expires_on is null or b.expires_on>=?)),0) available
            from products p join categories c on c.id=p.category_id
            where (?=false or p.active) and (lower(p.name) like ? escape '!' or lower(p.sku) like ? escape '!')
            order by p.name,p.id limit 26 offset ?
            """,Database.today(),active,"%"+search(q)+"%","%"+search(q)+"%",offset(page));
    }

    List<Map<String,Object>> choices() {
        return db.all("select id,name,sku,unit,price from products where active order by name,id");
    }

    @Transactional
    long saveCategory(Long id, Category input) {
        db.lockShop();
        var name=required(input.name(),100,"Укажите название категории.");
        if(id==null) return db.insert("insert into categories(name) values(?)",name);
        db.update("update categories set name=? where id=?",name,id);
        return id;
    }

    @Transactional
    long saveProduct(Long id,Product input) {
        db.lockShop();
        var category=identifier(input.categoryId());
        db.one("select id from categories where id=?",category);
        var name=required(input.name(),150,"Укажите название товара.");
        var sku=required(input.sku(),32,"Укажите артикул.");
        var unit=choice(input.unit(),"stem","piece");
        var price=money(input.price(),false,true);
        var threshold=count(input.threshold(),0,1000000);
        if(id==null) return db.insert("insert into products(category_id,name,sku,unit,price,threshold,active) values(?,?,?,?,?,?,?)",
            category,name,sku,unit,price,threshold,input.active());
        db.update("update products set category_id=?,name=?,sku=?,unit=?,price=?,threshold=?,active=? where id=?",
            category,name,sku,unit,price,threshold,input.active(),id);
        return id;
    }

    List<Map<String,Object>> customers(String q,int page) {
        String term=search(q);
        String digits=term.replaceAll("[^0-9]","");
        return db.all("""
            select id,name,phone,notes,created_at from customers
            where lower(name) like ? escape '!' or (? <> '' and phone like ?)
            order by name,id limit 26 offset ?
            ""","%"+term+"%",digits,"%"+digits+"%",offset(page));
    }

    Map<String,Object> customer(long id,int page) {
        var client=db.one("select id,name,phone,notes,created_at from customers where id=?",id);
        var result=new LinkedHashMap<String,Object>(client);
        result.put("orders",db.all("""
            select id,status,total,created_at,due_at from shop_orders where customer_id=?
            order by created_at desc,id desc limit 26 offset ?
            """,id,offset(page)));
        return result;
    }

    @Transactional
    long saveCustomer(Long id,Customer input) {
        var name=required(input.name(),120,"Укажите имя клиента.");
        var phone=phone(input.phone());
        var notes=value(input.notes(),1000);
        if(id==null) return db.insert("insert into customers(name,phone,notes) values(?,?,?)",name,phone,notes);
        db.update("update customers set name=?,phone=?,notes=? where id=?",name,phone,notes,id);
        return id;
    }

    List<Map<String,Object>> suppliers() { return db.all("select id,name,contact from suppliers order by name,id"); }

    @Transactional
    long saveSupplier(Supplier input) {
        return db.insert("insert into suppliers(name,contact) values(?,?)",
            required(input.name(),120,"Укажите поставщика."),value(input.contact(),120));
    }

    List<Map<String,Object>> recipes() {
        return db.all("select id,name,price,active from recipes order by name,id");
    }

    Map<String,Object> recipe(long id) {
        var recipe=new LinkedHashMap<>(db.one("select * from recipes where id=?",id));
        recipe.put("components",db.all("select c.product_id,p.name,c.quantity from components c join products p on p.id=c.product_id where c.recipe_id=? order by p.name,p.id",id));
        return recipe;
    }

    @Transactional
    long saveRecipe(Long id,Recipe input) {
        db.lockShop();
        var name=required(input.name(),150,"Укажите название букета.");
        var price=money(input.price(),false,true);
        if(input.components()==null || input.components().isEmpty() || input.components().size()>50)
            throw bad("Добавьте от 1 до 50 компонентов.");
        var ids=new HashSet<Long>();
        for(var line:input.components()) {
            if(line==null || !ids.add(identifier(line.productId()))) throw bad("Компоненты букета не должны повторяться.");
            count(line.quantity(),1,1000000);
            if(db.first("select id from products where id=? and active",line.productId()).isEmpty())
                throw bad("Выберите активные товары для состава.");
        }
        long recipeId;
        if(id==null) recipeId=db.insert("insert into recipes(name,price,active) values(?,?,?)",name,price,input.active());
        else {
            db.update("update recipes set name=?,price=?,active=? where id=?",name,price,input.active(),id);
            db.write("delete from components where recipe_id=?",id);
            recipeId=id;
        }
        for(var line:input.components()) db.write("insert into components values(?,?,?)",recipeId,line.productId(),line.quantity());
        return recipeId;
    }
}
