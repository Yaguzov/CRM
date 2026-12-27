package kg.flowercrm;

import java.security.Principal;
import java.time.LocalDate;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static kg.flowercrm.Inputs.*;

@RestController
@RequestMapping("/api")
class Api {
    private final Database db;
    private final StaffRepository staff;
    private final PasswordEncoder encoder;
    private final Catalog catalog;
    private final Stock stock;
    private final Sales sales;
    Api(Database db,StaffRepository staff,PasswordEncoder encoder,Catalog catalog,Stock stock,Sales sales) {
        this.db=db; this.staff=staff; this.encoder=encoder; this.catalog=catalog; this.stock=stock; this.sales=sales;
    }
    private Staff account(Principal p) {
        return staff.findByUsername(p.getName()).filter(u->u.enabled)
            .orElseThrow(()->new ResponseStatusException(HttpStatus.UNAUTHORIZED));
    }
    private static boolean manager(Staff u) { return u.role!=Staff.Role.EMPLOYEE; }
    private static Map<String,Long> idResult(long id) { return Map.of("id",id); }
    record StaffDetails(long id,String username,Staff.Role role,boolean enabled) {}
    record StaffInput(String username,String password,Staff.Role role,Boolean enabled) {}
    record ShopInput(String name) {}
    private static StaffDetails view(Staff u) { return new StaffDetails(u.id,u.username,u.role,u.enabled); }

    @GetMapping("/csrf") Map<String,String> csrf(CsrfToken token) { return Map.of("header",token.getHeaderName(),"token",token.getToken()); }
    @GetMapping("/session") Object session(Principal p) {
        var user=account(p);
        return Map.of("username",user.username,"role",user.role,"shop",db.one("select name from shops where id=1").get("name"));
    }
    @GetMapping("/staff") Object staffList() { return staff.findAll().stream().map(Api::view).toList(); }
    @PostMapping("/staff") @Transactional Object newStaff(@RequestBody StaffInput in) {
        var u=new Staff();
        u.username=required(in.username(),150,"Укажите логин.");
        u.passwordHash=encoder.encode(password(in.password()));
        if(in.role()==null) throw bad("Выберите роль.");
        u.role=in.role(); u.enabled=!Boolean.FALSE.equals(in.enabled());
        return view(staff.saveAndFlush(u));
    }
    @PutMapping("/staff/{id}") @Transactional Object editStaff(Principal p,@PathVariable long id,@RequestBody StaffInput in) {
        db.lockShop();
        var user=staff.findById(id).orElseThrow(Inputs::missing);
        if(in.role()==null) throw bad("Выберите роль.");
        boolean enabled=!Boolean.FALSE.equals(in.enabled());
        if(user.username.equals(p.getName()) && (!enabled || in.role()!=Staff.Role.OWNER))
            throw bad("Нельзя отключить свою учётную запись или изменить свою роль.");
        user.role=in.role(); user.enabled=enabled;
        if(in.password()!=null && !in.password().isBlank()) user.passwordHash=encoder.encode(password(in.password()));
        return view(staff.saveAndFlush(user));
    }
    @PutMapping("/shop") void shop(@RequestBody ShopInput in) {
        db.update("update shops set name=? where id=1",required(in.name(),120,"Укажите название магазина."));
    }
    @GetMapping("/categories") Object categories(){return catalog.categories();}
    @PostMapping("/categories") Object category(@RequestBody Catalog.Category in){return idResult(catalog.saveCategory(null,in));}
    @PutMapping("/categories/{id}") Object updateCategory(@PathVariable long id,@RequestBody Catalog.Category in){return idResult(catalog.saveCategory(id,in));}
    @GetMapping("/products") Object products(@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int page,
        @RequestParam(defaultValue="false") boolean active){return catalog.products(q,page,active);}
    @GetMapping("/products/choices") Object choices(){return catalog.choices();}
    @PostMapping("/products") Object product(@RequestBody Catalog.Product in){return idResult(catalog.saveProduct(null,in));}
    @PutMapping("/products/{id}") Object updateProduct(@PathVariable long id,@RequestBody Catalog.Product in){return idResult(catalog.saveProduct(id,in));}
    @GetMapping("/customers") Object customers(@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int page){return catalog.customers(q,page);}
    @GetMapping("/customers/{id}") Object customer(@PathVariable long id,@RequestParam(defaultValue="0") int page){return catalog.customer(id,page);}
    @PostMapping("/customers") Object newCustomer(@RequestBody Catalog.Customer in){return idResult(catalog.saveCustomer(null,in));}
    @PutMapping("/customers/{id}") Object saveCustomer(@PathVariable long id,@RequestBody Catalog.Customer in){return idResult(catalog.saveCustomer(id,in));}
    @GetMapping("/suppliers") Object suppliers(){return catalog.suppliers();}
    @PostMapping("/suppliers") Object supplier(@RequestBody Catalog.Supplier in){return idResult(catalog.saveSupplier(in));}
    @GetMapping("/batches") Object batches(Principal p,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int page){
        return stock.batches(q,page,manager(account(p)));
    }
    @GetMapping("/movements") Object movements(@RequestParam(defaultValue="0") int page){return stock.movements(page);}
    @PostMapping("/batches") Object receive(Principal p,@RequestBody Stock.Receipt in){return idResult(stock.receive(account(p).id,in));}
    @PostMapping("/batches/{id}/change") void stockChange(Principal p,@PathVariable long id,@RequestBody Stock.Change in){stock.change(account(p).id,id,in);}
    @GetMapping("/recipes") Object recipes(){return catalog.recipes();}
    @GetMapping("/recipes/{id}") Object recipe(@PathVariable long id){return catalog.recipe(id);}
    @PostMapping("/recipes") Object recipe(@RequestBody Catalog.Recipe in){return idResult(catalog.saveRecipe(null,in));}
    @PutMapping("/recipes/{id}") Object updateRecipe(@PathVariable long id,@RequestBody Catalog.Recipe in){return idResult(catalog.saveRecipe(id,in));}
    @GetMapping("/orders") Object orders(@RequestParam(defaultValue="") String status,@RequestParam(defaultValue="0") int page){return sales.orders(status,page);}
    @GetMapping("/orders/{id}") Object order(Principal p,@PathVariable long id){return sales.order(id,manager(account(p)));}
    @PostMapping("/orders") Object order(Principal p,@RequestBody Sales.NewOrder in){return idResult(sales.reserve(account(p).id,in));}
    @PostMapping("/orders/{id}/action") void action(Principal p,@PathVariable long id,@RequestBody Sales.Action in){sales.change(account(p).id,id,in);}
    @GetMapping("/report") Object report(@RequestParam(required=false) LocalDate date){return sales.report(date);}

    @ExceptionHandler(ResponseStatusException.class) ResponseEntity<Map<String,String>> invalid(ResponseStatusException e) {
        if(e.getStatusCode().is5xxServerError()) return ResponseEntity.status(e.getStatusCode()).body(Map.of("message","Ошибка сервера."));
        return ResponseEntity.status(e.getStatusCode()).body(Map.of("message",Objects.requireNonNullElse(e.getReason(),"Проверьте запрос.")));
    }
    @ExceptionHandler(DataIntegrityViolationException.class) ResponseEntity<Map<String,String>> conflict(DataIntegrityViolationException e){
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message","Запись с такими данными уже есть или связана с другой записью."));
    }
}
