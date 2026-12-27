package kg.flowercrm;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static kg.flowercrm.Inputs.*;
import static kg.flowercrm.Database.*;

@Service
class Stock {
    private final Database db;
    Stock(Database db){this.db=db;}
    record Receipt(Long productId,Long supplierId,Integer quantity,BigDecimal unitCost,LocalDate arrivedOn,LocalDate expiresOn,UUID requestKey){}
    record Change(String action,Integer quantity,String reason,UUID requestKey){}

    List<Map<String,Object>> batches(String q,int page,boolean manager) {
        String match="%"+search(q)+"%";
        return db.all("""
            select b.id,b.product_id,p.name,p.sku,s.name supplier,b.arrived_on,b.expires_on,b.received,b.available,
                b.expires_on<? expired
            """+(manager?",b.unit_cost\n":"")+"""
            from batches b join products p on p.id=b.product_id join suppliers s on s.id=b.supplier_id
            where b.available>0 and (lower(p.name) like ? escape '!' or lower(p.sku) like ? escape '!')
            order by b.expires_on nulls last,b.arrived_on,b.id limit 26 offset ?
            """,today(),match,match,offset(page));
    }

    List<Map<String,Object>> movements(int page) {
        return db.all("""
            select m.id,m.batch_id,m.order_id,p.name,m.kind,m.quantity,m.reason,m.created_at
            from movements m join batches b on b.id=m.batch_id join products p on p.id=b.product_id
            order by m.created_at desc,m.id desc limit 26 offset ?
            """,offset(page));
    }

    @Transactional
    long receive(long actor,Receipt in) {
        db.lockShop();
        UUID key=key(in.requestKey());
        var existing=db.first("select id from batches where request_key=?",key);
        if(existing.isPresent()) return id(existing.get(),"id");
        long product=identifier(in.productId()), supplier=identifier(in.supplierId());
        int quantity=count(in.quantity(),1,1000000);
        var cost=money(in.unitCost(),false,true);
        var arrived=in.arrivedOn()==null?today():in.arrivedOn();
        if(arrived.isAfter(today()) || (in.expiresOn()!=null && in.expiresOn().isBefore(arrived)))
            throw bad("Проверьте дату прихода и срок годности.");
        db.one("select id from products where id=? and active",product);
        db.one("select id from suppliers where id=?",supplier);
        long batch=db.insert("""
            insert into batches(product_id,supplier_id,arrived_on,expires_on,received,available,unit_cost,request_key)
            values(?,?,?,?,?,?,?,?)
            """,product,supplier,arrived,in.expiresOn(),quantity,quantity,cost,key);
        move(batch,null,actor,"receipt",quantity,"",null);
        return batch;
    }

    @Transactional
    void change(long actor,long batch,Change in) {
        db.lockShop();
        UUID key=key(in.requestKey());
        if(db.first("select id from movements where batch_id=? and request_key=?",batch,key).isPresent()) return;
        var row=db.one("select available from batches where id=?",batch);
        int available=((Number)row.get("available")).intValue();
        int value=count(in.quantity(),0,1000000);
        var reason=required(in.reason(),250,"Укажите причину.");
        var action=choice(in.action(),"waste","count");
        if(value>available || (action.equals("waste") && value==0))
            throw bad("Количество не должно превышать учётный остаток. Излишек оформите отдельным приходом.");
        int remaining=action.equals("waste")?available-value:value;
        if(remaining==available) return;
        db.write("update batches set available=? where id=?",remaining,batch);
        move(batch,null,actor,action.equals("waste")?"waste":"adjust",remaining-available,reason,key);
    }

    BigDecimal consume(long actor,long order,long product,long need,LocalDate usableOn) {
        var rows=db.all("""
            select id,available,unit_cost from batches where product_id=? and available>0 and
              (expires_on is null or expires_on>=?)
            order by expires_on nulls last,arrived_on,id for update
            """,product,usableOn);
        BigDecimal cost=BigDecimal.ZERO;
        for(var row:rows) {
            int used=(int)Math.min(need,id(row,"available"));
            long batch=id(row,"id");
            db.write("update batches set available=available-? where id=?",used,batch);
            move(batch,order,actor,"reserve",-used,"",null);
            cost=cost.add(decimal(row,"unit_cost").multiply(BigDecimal.valueOf(used)));
            need-=used;
            if(need==0) return cost;
        }
        throw bad("Недостаточно остатка: "+db.one("select name from products where id=?",product).get("name")+".");
    }

    void release(long actor,long order) {
        for(var row: db.all("select batch_id,quantity from movements where order_id=? and kind='reserve' order by id",order)) {
            long batch=id(row,"batch_id"); int delta=-((Number)row.get("quantity")).intValue();
            db.write("update batches set available=available+? where id=?",delta,batch);
            move(batch,order,actor,"return",delta,"Отмена заказа",null);
        }
    }

    void move(long batch,Long order,long actor,String kind,int amount,String reason,UUID key) {
        db.write("insert into movements(batch_id,order_id,actor_id,kind,quantity,reason,request_key) values(?,?,?,?,?,?,?)",
            batch,order,actor,kind,amount,reason,key);
    }
}
