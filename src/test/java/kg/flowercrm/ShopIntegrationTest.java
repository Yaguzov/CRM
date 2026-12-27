package kg.flowercrm;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ShopIntegrationTest {
    @Autowired Catalog catalog;
    @Autowired Stock stock;
    @Autowired Sales sales;
    @Autowired JdbcTemplate jdbc;
    @Autowired StaffRepository staff;
    @Autowired PasswordEncoder encoder;
    @Autowired MockMvc http;

    long shopOwner,product,supplier,category,client;
    static BigDecimal decimal(String n) { return new BigDecimal(n); }

    @DynamicPropertySource
    static void testDatabase(DynamicPropertyRegistry registry){
        String url=System.getenv().getOrDefault("CRM_TEST_DB_URL","jdbc:postgresql://127.0.0.1:5432/flower_test");
        if(!url.matches("jdbc:postgresql://[^/]+/[a-zA-Z0-9_]+_test"))
            throw new IllegalArgumentException("CRM_TEST_DB_URL must point to a dedicated database ending in _test");
        registry.add("spring.datasource.url",()->url);
    }

    @BeforeEach void seed(){
        var db=jdbc.queryForObject("select current_database()",String.class);
        assertThat(db).endsWith("_test");
        jdbc.update("truncate categories,staff,customers,suppliers,recipes restart identity cascade");
        var owner=new Staff();owner.username="owner";owner.role=Staff.Role.OWNER;owner.passwordHash=encoder.encode("only-for-tests-123");
        shopOwner=staff.save(owner).id;
        category=catalog.saveCategory(null,new Catalog.Category("Цветы"));
        product=catalog.saveProduct(null,new Catalog.Product(category,"Роза","R-1","stem",decimal("80"),3,true));
        supplier=catalog.saveSupplier(new Catalog.Supplier("Поставщик",""));
        client=catalog.saveCustomer(null,new Catalog.Customer("Тест Клиент","0555 123 456",""));
    }
    private long receive(int n,LocalDate expires,UUID key){
        return stock.receive(shopOwner,new Stock.Receipt(product,supplier,n,decimal("45"),Database.today(),expires,key));
    }
    private Sales.NewOrder order(Long customer,OffsetDateTime time,int qty,UUID key){
        return new Sales.NewOrder(customer,"pickup","",time,"",List.of(new Sales.Line(product,null,qty)),key);
    }
    private long value(String sql,Object... args){return jdbc.queryForObject(sql,Long.class,args);}
    private void pay(long order,String amount,UUID key){sales.change(shopOwner,order,new Sales.Action("pay","cash",decimal(amount),null,null,key));}
    private void cancel(long order,String amount){sales.change(shopOwner,order,new Sales.Action("cancel",null,null,true,decimal(amount),null));}

    @Test void receiptAndWasteDoNotRepeat() {
        UUID receipt=UUID.randomUUID(),waste=UUID.randomUUID();
        long batch=receive(10,null,receipt);
        assertThat(receive(10,null,receipt)).isEqualTo(batch);
        var action=new Stock.Change("waste",2,"Испорчено",waste);
        stock.change(shopOwner,batch,action);stock.change(shopOwner,batch,action);
        assertThat(value("select available from batches where id=?",batch)).isEqualTo(8);
        assertThat(value("select count(*) from movements")).isEqualTo(2);
    }

    @Test void recountLowersStockButCannotAddStock() {
        long batch=receive(10,null,UUID.randomUUID());
        stock.change(shopOwner,batch,new Stock.Change("count",6,"Пересчёт",UUID.randomUUID()));
        assertThat(value("select available from batches where id=?",batch)).isEqualTo(6);
        assertThatThrownBy(()->stock.change(shopOwner,batch,new Stock.Change("count",7,"Пересчёт",UUID.randomUUID())))
            .isInstanceOf(ResponseStatusException.class);
    }

    @Test void preorderAvoidsBatchExpiringBeforePickup() {
        var today=Database.today();
        long old=receive(10,today,UUID.randomUUID()), fresh=receive(10,today.plusDays(4),UUID.randomUUID());
        var time=today.plusDays(2).atTime(12,0).atZone(Database.SHOP_ZONE).toOffsetDateTime();
        sales.reserve(shopOwner,order(client,time,3,UUID.randomUUID()));
        assertThat(value("select available from batches where id=?",old)).isEqualTo(10);
        assertThat(value("select available from batches where id=?",fresh)).isEqualTo(7);
    }

    @Test void bouquetUsesEarliestStockAndCancelRestoresIt() {
        long old=receive(3,Database.today().plusDays(2),UUID.randomUUID()), fresh=receive(10,null,UUID.randomUUID());
        var recipe=catalog.saveRecipe(null,new Catalog.Recipe("Букет",decimal("500"),true,List.of(new Catalog.Component(product,5))));
        var n=new Sales.NewOrder(null,"pickup","",null,"",List.of(new Sales.Line(null,recipe,1)),UUID.randomUUID());
        var id=sales.reserve(shopOwner,n);
        assertThat(sales.reserve(shopOwner,n)).isEqualTo(id);
        assertThat(Database.decimal(sales.order(id,true),"cost")).isEqualByComparingTo("225");
        assertThat(value("select available from batches where id=?",old)).isZero();
        assertThat(value("select available from batches where id=?",fresh)).isEqualTo(8);
        cancel(id,"0");
        assertThat(value("select available from batches where id=?",old)).isEqualTo(3);
        assertThat(value("select available from batches where id=?",fresh)).isEqualTo(10);
    }

    @Test void insufficientStockRollsBackAllPartialChanges() {
        long batch=receive(1,null,UUID.randomUUID());
        assertThatThrownBy(()->sales.reserve(shopOwner,order(null,null,2,UUID.randomUUID()))).isInstanceOf(ResponseStatusException.class);
        assertThat(value("select count(*) from shop_orders")).isZero();
        assertThat(value("select count(*) from movements where kind='reserve'")).isZero();
        assertThat(value("select available from batches where id=?",batch)).isEqualTo(1);
    }

    @Test void concurrentStaffCannotBothReserveLastItem() throws Exception {
        receive(1,null,UUID.randomUUID());
        var start=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        Callable<Boolean> task=()->{
            if(!start.await(5,TimeUnit.SECONDS)) throw new IllegalStateException("Timed out");
            try{sales.reserve(shopOwner,order(null,null,1,UUID.randomUUID()));return true;}
            catch(ResponseStatusException e){if(e.getStatusCode().value()==400)return false;throw e;}
        };
        try{
            var a=pool.submit(task);var b=pool.submit(task);start.countDown();
            assertThat(List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
        }finally{pool.shutdownNow();}
    }

    @Test void partialPaymentsAllowCompletionAndCannotBeRecordedTwice() {
        receive(2,null,UUID.randomUUID());
        long id=sales.reserve(shopOwner,order(client,null,2,UUID.randomUUID()));
        var key=UUID.randomUUID();
        pay(id,"50",key);pay(id,"50",key);
        assertThatThrownBy(()->sales.change(shopOwner,id,new Sales.Action("complete",null,null,null,null,null)))
            .isInstanceOf(ResponseStatusException.class);
        pay(id,"110",UUID.randomUUID());
        sales.change(shopOwner,id,new Sales.Action("complete",null,null,null,null,null));
        assertThat(sales.order(id,false).get("status")).isEqualTo("completed");
        assertThat(value("select count(*) from payments")).isEqualTo(2);
    }

    @Test void cancellationRequiresCurrentRefundAmountAndReportsRefund() {
        long batch=receive(1,null,UUID.randomUUID());
        long id=sales.reserve(shopOwner,order(client,null,1,UUID.randomUUID()));
        pay(id,"30",UUID.randomUUID());
        assertThatThrownBy(()->cancel(id,"20")).isInstanceOf(ResponseStatusException.class);
        assertThat(value("select available from batches where id=?",batch)).isZero();
        cancel(id,"30");
        assertThat(value("select available from batches where id=?",batch)).isEqualTo(1);
        assertThat((BigDecimal)sales.report(Database.today()).get("net")).isEqualByComparingTo("0");
        assertThat(value("select count(*) from payments where refunded_at is not null")).isEqualTo(1);
    }

    @Test void expiredReservationCannotBeCompleted() {
        long batch=receive(1,null,UUID.randomUUID());
        long id=sales.reserve(shopOwner,order(null,null,1,UUID.randomUUID()));
        jdbc.update("update batches set arrived_on=?,expires_on=? where id=?",Database.today().minusDays(2),Database.today().minusDays(1),batch);
        assertThatThrownBy(()->sales.change(shopOwner,id,new Sales.Action("cash_sale",null,null,null,null,null)))
            .isInstanceOf(ResponseStatusException.class);
        assertThat(value("select count(*) from payments")).isZero();
    }

    @Test void customerSearchNormalizesPhoneAndCyrillic() {
        assertThat(catalog.customers("тЕсТ",0)).hasSize(1);
        assertThat(catalog.customers("+996 555",0)).hasSize(1);
        assertThat(catalog.customer(client,0).get("phone")).isEqualTo("+996555123456");
    }

    @Test void requestAuthenticationAndCsrfAreRequired() throws Exception {
        http.perform(get("/api/products")).andExpect(status().isUnauthorized());
        http.perform(get("/api/csrf")).andExpect(status().isOk()).andExpect(jsonPath("$.token").exists());
        http.perform(post("/api/categories").with(user("owner").roles("OWNER")).contentType("application/json").content("{\"name\":\"Notes\"}"))
            .andExpect(status().isForbidden());
        http.perform(post("/api/categories").with(user("owner").roles("OWNER")).with(csrf()).contentType("application/json").content("{\"name\":\"Notes\"}"))
            .andExpect(status().isOk());
    }

    @Test void employeeCannotSeeCostsOrWriteInventory() throws Exception {
        receive(1,null,UUID.randomUUID());
        var employee=new Staff();employee.username="cashier";employee.role=Staff.Role.EMPLOYEE;employee.passwordHash=encoder.encode("only-for-tests-123");staff.save(employee);
        http.perform(get("/api/batches").with(user("cashier").roles("EMPLOYEE"))).andExpect(status().isOk()).andExpect(jsonPath("$[0].unit_cost").doesNotExist());
        http.perform(get("/api/batches").with(user("owner").roles("OWNER"))).andExpect(status().isOk()).andExpect(jsonPath("$[0].unit_cost").value(45))
            .andExpect(jsonPath("$[0].arrived_on").value(Database.today().toString()));
        http.perform(get("/api/report").with(user("cashier").roles("EMPLOYEE"))).andExpect(status().isForbidden());
        http.perform(get("/api/staff").with(user("cashier").roles("EMPLOYEE"))).andExpect(status().isForbidden());
        http.perform(post("/api/batches").with(user("cashier").roles("EMPLOYEE")).with(csrf()).contentType("application/json").content("{}")).andExpect(status().isForbidden());
    }

    @Test void sessionStopsWorkingAfterStaffDisabled() throws Exception {
        var employee=new Staff();employee.username="cashier";employee.role=Staff.Role.EMPLOYEE;employee.passwordHash=encoder.encode("only-for-tests-123");employee=staff.save(employee);
        var result=http.perform(post("/api/session/login").with(csrf()).param("username","cashier").param("password","only-for-tests-123")).andExpect(status().isNoContent()).andReturn();
        var session=(org.springframework.mock.web.MockHttpSession)result.getRequest().getSession(false);
        http.perform(get("/api/session").servletPath("/api/session").session(session)).andExpect(status().isOk());
        employee.enabled=false;staff.saveAndFlush(employee);
        http.perform(get("/api/session").servletPath("/api/session").session(session)).andExpect(status().isUnauthorized());
    }
}
