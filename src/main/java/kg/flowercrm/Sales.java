package kg.flowercrm;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static kg.flowercrm.Database.*;
import static kg.flowercrm.Inputs.*;

@Service
class Sales {
    private final Database db;
    private final Stock stock;
    Sales(Database db,Stock stock) { this.db=db; this.stock=stock; }
    record Line(Long productId,Long recipeId,Integer quantity) {}
    record NewOrder(Long customerId,String delivery,String address,OffsetDateTime dueAt,String note,List<Line> lines,UUID requestKey) {}
    record Action(String action,String method,BigDecimal amount,Boolean refunded,BigDecimal expectedRefund,UUID requestKey) {}
    private static final String ORDER_DATA="""
        select o.id,o.customer_id,o.actor_id,o.status,o.delivery,o.address,o.due_at,o.note,o.total,
               o.created_at,o.completed_at,o.cancelled_at,c.name customer,
               coalesce((select sum(p.amount) from payments p where p.order_id=o.id and p.refunded_at is null),0) paid
        """;
    private static final String ORDER_FROM=" from shop_orders o left join customers c on c.id=o.customer_id ";

    List<Map<String,Object>> orders(String status,int page) {
        if(status==null) status="";
        choice(status,"","reserved","completed","cancelled");
        return db.all(ORDER_DATA+ORDER_FROM+" where (?='' or o.status=?) order by o.created_at desc,o.id desc limit 26 offset ?",
            status,status,offset(page));
    }

    Map<String,Object> order(long id,boolean manager) {
        var data=new LinkedHashMap<>(db.one(ORDER_DATA+(manager?",o.cost":"")+ORDER_FROM+" where o.id=?",id));
        data.put("lines",db.all("select id,name,quantity,unit_price from order_lines where order_id=? order by id",id));
        data.put("payments",db.all("select id,method,amount,created_at,refunded_at from payments where order_id=? order by id",id));
        return data;
    }

    @Transactional
    long reserve(long actor,NewOrder in) {
        db.lockShop();
        UUID request=key(in.requestKey());
        var existing=db.first("select id,actor_id from shop_orders where request_key=?",request);
        if(existing.isPresent()){
            if(id(existing.get(),"actor_id")!=actor) throw bad("Обновите форму заказа.");
            return id(existing.get(),"id");
        }
        if(in.lines()==null || in.lines().isEmpty() || in.lines().size()>50)
            throw bad("Добавьте от 1 до 50 позиций.");
        var delivery=choice(in.delivery(),"pickup","courier");
        var address=value(in.address(),250);
        if(delivery.equals("courier") && address.isEmpty()) throw bad("Укажите адрес доставки.");
        if(in.customerId()!=null) db.one("select id from customers where id=?",in.customerId());
        if(in.dueAt()!=null && (in.customerId()==null || in.dueAt().isBefore(OffsetDateTime.now())))
            throw bad("Для предзаказа выберите клиента и укажите будущее время выдачи.");
        if(delivery.equals("courier") && in.customerId()==null) throw bad("Для доставки выберите клиента.");
        var usable=in.dueAt()==null?today():in.dueAt().atZoneSameInstant(SHOP_ZONE).toLocalDate();
        long order=db.insert("""
            insert into shop_orders(customer_id,actor_id,delivery,address,due_at,note,request_key)
            values(?,?,?,?,?,?,?)
            """,in.customerId(),actor,delivery,address,in.dueAt(),value(in.note(),300),request);
        Map<Long,Long> demand=new TreeMap<>();
        BigDecimal total=BigDecimal.ZERO;
        for(var line:in.lines()){
            if(line==null || (line.productId()==null)==(line.recipeId()==null)) throw bad("Выберите товар или букет.");
            int qty=count(line.quantity(),1,1000000);
            Map<String,Object> item;
            if(line.productId()!=null) {
                item=db.one("select id,name,price from products where id=? and active",line.productId());
                demand.merge(line.productId(),(long)qty,Long::sum);
            } else {
                item=db.one("select id,name,price from recipes where id=? and active",line.recipeId());
                var composition=db.all("""
                    select c.product_id,c.quantity,p.active from components c join products p on p.id=c.product_id where recipe_id=?
                    """,line.recipeId());
                if(composition.isEmpty() || composition.stream().anyMatch(m->!Boolean.TRUE.equals(m.get("active"))))
                    throw bad("Проверьте состав букета.");
                for(var c:composition) demand.merge(id(c,"product_id"),id(c,"quantity")*qty,Long::sum);
            }
            var price=decimal(item,"price");
            total=total.add(price.multiply(BigDecimal.valueOf(qty)));
            db.write("insert into order_lines(order_id,name,quantity,unit_price) values(?,?,?,?)",order,item.get("name"),qty,price);
        }
        money(total,false,false);
        var cost=BigDecimal.ZERO;
        for(var item:demand.entrySet()) cost=cost.add(stock.consume(actor,order,item.getKey(),item.getValue(),usable));
        money(cost,false,false);
        db.write("update shop_orders set total=?,cost=? where id=?",total,cost,order);
        return order;
    }

    @Transactional
    void change(long actor,long order,Action in) {
        db.lockShop();
        var action=choice(in.action(),"pay","complete","cash_sale","cancel");
        var row=db.one(ORDER_DATA+ORDER_FROM+" where o.id=?",order);
        UUID request=action.equals("pay")?key(in.requestKey()):null;
        if(request!=null && db.first("select id from payments where order_id=? and request_key=?",order,request).isPresent()) return;
        if(!"reserved".equals(row.get("status"))) throw bad("Этот заказ уже закрыт.");
        var paid=decimal(row,"paid"); var total=decimal(row,"total");
        switch(action) {
            case "pay" -> {
                var amount=money(in.amount(),true,false);
                var method=choice(in.method(),"cash","card","transfer");
                if(amount.compareTo(total.subtract(paid))>0) throw bad("Сумма превышает остаток к оплате.");
                addPayment(actor,order,amount,method,request);
            }
            case "complete","cash_sale" -> {
                if(action.equals("cash_sale")){
                    if(paid.signum()!=0 || row.get("due_at")!=null || !"pickup".equals(row.get("delivery")))
                        throw bad("Быстрая продажа доступна только без предоплаты, доставки и времени выдачи.");
                    if(total.signum()>0) addPayment(actor,order,total,"cash",null);
                    paid=total;
                }
                if(paid.compareTo(total)!=0) throw bad("Перед завершением отметьте полную оплату.");
                if(db.first("""
                    select m.id from movements m join batches b on b.id=m.batch_id
                    where m.order_id=? and m.kind='reserve' and b.expires_on<? limit 1
                    """,order,today()).isPresent()) throw bad("В резерве просроченная партия. Отмените заказ и оформите заново.");
                db.write("update shop_orders set status='completed',completed_at=now() where id=?",order);
            }
            case "cancel" -> {
                if(paid.signum()!=0 && (!Boolean.TRUE.equals(in.refunded()) || in.expectedRefund()==null
                    || paid.compareTo(in.expectedRefund())!=0))
                    throw bad("Сначала верните актуальную сумму клиенту. Если оплата изменилась, обновите страницу.");
                stock.release(actor,order);
                db.write("update payments set refunded_at=now() where order_id=? and refunded_at is null",order);
                db.write("update shop_orders set status='cancelled',cancelled_at=now() where id=?",order);
            }
        }
    }

    private void addPayment(long actor,long order,BigDecimal amount,String method,UUID key) {
        db.write("insert into payments(order_id,actor_id,method,amount,request_key) values(?,?,?,?,?)",order,actor,method,amount,key);
    }

    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    Map<String,Object> report(LocalDate date) {
        var day=date==null?today():date;
        var start=day.atStartOfDay(SHOP_ZONE).toOffsetDateTime();
        var end=day.plusDays(1).atStartOfDay(SHOP_ZONE).toOffsetDateTime();
        var results=db.all("""
            with methods(method,ordinal) as (values ('cash',1),('card',2),('transfer',3))
            select m.method,coalesce(sum(p.amount) filter(where p.created_at>=? and p.created_at<?),0) received,
              coalesce(sum(p.amount) filter(where p.refunded_at>=? and p.refunded_at<?),0) refunded
            from methods m left join payments p on m.method=p.method
              and ((p.created_at>=? and p.created_at<?) or (p.refunded_at>=? and p.refunded_at<?))
            group by m.method,m.ordinal order by m.ordinal
            """,start,end,start,end,start,end,start,end);
        var losses=db.one("""
            select coalesce(sum(-m.quantity*b.unit_cost),0) losses from movements m join batches b on b.id=m.batch_id
            where m.kind in ('adjust','waste') and m.created_at>=? and m.created_at<?
            """,start,end);
        var complete=db.one("""
            select count(*) orders,coalesce(sum(total),0) revenue,coalesce(sum(cost),0) cost
            from shop_orders where status='completed' and completed_at>=? and completed_at<?
            """,start,end);
        var unpaid=db.one("""
            select count(*) orders,coalesce(sum(due),0) total from (
              select o.total-coalesce((select sum(p.amount) from payments p where p.order_id=o.id and p.refunded_at is null),0) due
                from shop_orders o where o.status='reserved'
            ) balances where due>0
            """);
        BigDecimal net=results.stream().map(r->decimal(r,"received").subtract(decimal(r,"refunded"))).reduce(BigDecimal.ZERO,BigDecimal::add);
        return Map.of("date",day,"payments",results,"net",net,"losses",losses.get("losses"),"completed",complete,"unpaid",unpaid);
    }
}
