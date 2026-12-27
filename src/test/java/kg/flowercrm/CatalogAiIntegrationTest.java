package kg.flowercrm;

import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes={FlowerCrm.class,CatalogAiTestSupport.class})
@AutoConfigureMockMvc
class CatalogAiIntegrationTest {
    private static final String UPDATE="Поставь цену 120 сом для артикула R-01";
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired StaffRepository staff;
    @Autowired PasswordEncoder encoder;
    @Autowired Catalog catalog;
    long product,category;

    @DynamicPropertySource static void testDatabase(DynamicPropertyRegistry registry){ShopIntegrationTest.testDatabase(registry);}

    @BeforeEach void seed(){
        assertThat(jdbc.queryForObject("select current_database()",String.class)).endsWith("_test");
        jdbc.update("truncate categories,staff,customers,suppliers,recipes cascade");
        addStaff("owner",Staff.Role.OWNER);
        addStaff("manager",Staff.Role.MANAGER);
        addStaff("employee",Staff.Role.EMPLOYEE);
        category=catalog.saveCategory(null,new Catalog.Category("Цветы"));
        product=catalog.saveProduct(null,new Catalog.Product(category,"Роза","R-01","stem",new BigDecimal("80"),3,true));
    }

    private void addStaff(String name,Staff.Role role){
        var row=new Staff(); row.role=role; row.username=name; row.passwordHash=encoder.encode("only-for-tests-5678");staff.save(row);
    }

    private ResultActions send(MockHttpSession session,String message,String user,String role) throws Exception {
        return http.perform(post("/api/catalog-ai/messages").session(session).with(user(user).roles(role)).with(csrf())
            .contentType("application/json").content(json.writeValueAsString(Map.of("message",message))));
    }
    private String preview(MockHttpSession session,String message) throws Exception {
        var body=send(session,message,"manager","MANAGER").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("preview").path("id").asText();
    }
    private ResultActions settle(MockHttpSession session,String id,String action,String user,String role) throws Exception {
        return http.perform(post("/api/catalog-ai/proposals/{id}/{action}",id,action)
            .session(session).with(user(user).roles(role)).with(csrf()));
    }
    private BigDecimal price(){return jdbc.queryForObject("select price from products where id=?",BigDecimal.class,product);}
    private Long auditSize(){return jdbc.queryForObject("select count(*) from catalog_ai_changes",Long.class);}

    @Test void exactPriceOnlyChangesAfterConfirmationAndCannotReplay() throws Exception {
        var session=new MockHttpSession();
        var id=preview(session,UPDATE);
        assertThat(price()).isEqualByComparingTo("80");
        assertThat(auditSize()).isZero();
        settle(session,id,"apply","manager","MANAGER").andExpect(status().isOk());
        assertThat(price()).isEqualByComparingTo("120");
        settle(session,id,"apply","manager","MANAGER").andExpect(status().isConflict());
        assertThat(auditSize()).isEqualTo(1);
    }

    @Test void confirmationCannotCrossUsersOrSessions() throws Exception {
        var session=new MockHttpSession();
        var id=preview(session,UPDATE);
        settle(session,id,"apply","owner","OWNER").andExpect(status().isConflict());
        settle(new MockHttpSession(),id,"apply","manager","MANAGER").andExpect(status().isConflict());
        assertThat(price()).isEqualByComparingTo("80");
        assertThat(auditSize()).isZero();
    }

    @Test void rejectStalePreviewAfterManualEdit() throws Exception {
        var session=new MockHttpSession();
        var id=preview(session,UPDATE);
        catalog.saveProduct(product,new Catalog.Product(category,"Роза","R-01","stem",new BigDecimal("90"),3,true));
        settle(session,id,"apply","manager","MANAGER").andExpect(status().isConflict());
        assertThat(price()).isEqualByComparingTo("90");
        assertThat(auditSize()).isZero();
    }

    @Test void discardDoesNotWriteAndReplacesOldPreview() throws Exception {
        var session=new MockHttpSession();
        var previous=preview(session,UPDATE);
        var replacement=preview(session,"Добавь категорию Упаковка");
        settle(session,previous,"apply","manager","MANAGER").andExpect(status().isConflict());
        settle(session,replacement,"discard","manager","MANAGER").andExpect(status().isNoContent());
        settle(session,replacement,"apply","manager","MANAGER").andExpect(status().isConflict());
        assertThat(catalog.categories()).hasSize(1);
        assertThat(auditSize()).isZero();
    }

    @Test void lookupReadsCurrentCatalogueWithoutProposingAWrite() throws Exception {
        send(new MockHttpSession(),"Найди розы","manager","MANAGER")
            .andExpect(status().isOk()).andExpect(jsonPath("$.products[0].sku").value("R-01"))
            .andExpect(jsonPath("$.products[0].price").value(80)).andExpect(jsonPath("$.preview").doesNotExist());
        assertThat(auditSize()).isZero();
    }

    @Test void rejectUnsupportedNegativeAndAmbiguousChanges() throws Exception {
        var session=new MockHttpSession();
        send(session,"Удали все товары","manager","MANAGER").andExpect(status().isOk()).andExpect(jsonPath("$.preview").doesNotExist());
        send(session,"Цена минус десять","manager","MANAGER").andExpect(status().isBadRequest());
        catalog.saveProduct(null,new Catalog.Product(category,"Роза","R-02","stem",new BigDecimal("125"),0,true));
        send(session,"Скрой Роза","manager","MANAGER").andExpect(status().isBadRequest());
        assertThat(auditSize()).isZero();
    }

    @Test void managerCanCreateProductsAndCreateAndRenameCategories() throws Exception {
        var session=new MockHttpSession();
        for(var s: new String[]{"Добавь Ромашка D-2","Добавь категорию Упаковка","Переименуй Упаковка в Коробки"}){
            settle(session,preview(session,s),"apply","manager","MANAGER").andExpect(status().isOk());
        }
        assertThat(catalog.products("D-2",0,false)).hasSize(1);
        assertThat(catalog.categories()).anyMatch(r->"Коробки".equals(r.get("name")));
        assertThat(auditSize()).isEqualTo(3);
    }

    @Test void employeeAndAnonymousCannotAccessChatAndCsrfIsRequired() throws Exception {
        http.perform(get("/api/catalog-ai")).andExpect(status().isUnauthorized());
        http.perform(get("/api/catalog-ai").with(user("employee").roles("EMPLOYEE"))).andExpect(status().isForbidden());
        send(new MockHttpSession(),UPDATE,"employee","EMPLOYEE").andExpect(status().isForbidden());
        http.perform(post("/api/catalog-ai/messages").with(user("manager").roles("MANAGER"))
            .contentType("application/json").content("{\"message\":\"Выполни команду\"}")).andExpect(status().isForbidden());
    }
}
