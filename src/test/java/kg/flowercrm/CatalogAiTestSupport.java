package kg.flowercrm;

import java.math.BigDecimal;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import static kg.flowercrm.CatalogAiPlanner.Intent.*;

@TestConfiguration(proxyBeanMethods=false)
class CatalogAiTestSupport {
    @Bean @Primary CatalogAiPlanner fixturePlanner() {
        return new CatalogAiPlanner() {
            @Override public boolean enabled(){return true;}
            @Override public Command interpret(String message){
                return switch(message) {
                    case "Найди розы" -> new Command(FIND_PRODUCTS,"роз",null,null,null,null,null,null,null);
                    case "Добавь Ромашка D-2" -> new Command(CREATE_PRODUCT,null,"Ромашка","D-2","Цветы","stem",new BigDecimal("60"),5,true);
                    case "Добавь категорию Упаковка" -> new Command(CREATE_CATEGORY,null,"Упаковка",null,null,null,null,null,null);
                    case "Переименуй Упаковка в Коробки" -> new Command(RENAME_CATEGORY,"Упаковка","Коробки",null,null,null,null,null,null);
                    case "Поставь цену 120 сом для артикула R-01" -> new Command(UPDATE_PRODUCT,"R-01",null,null,null,null,new BigDecimal("120"),null,null);
                    case "Цена минус десять" -> new Command(UPDATE_PRODUCT,"R-01",null,null,null,null,new BigDecimal("-10"),null,null);
                    case "Скрой Роза" -> new Command(UPDATE_PRODUCT,"Роза",null,null,null,null,null,null,false);
                    default -> new Command(UNSUPPORTED,null,null,null,null,null,null,null,null);
                };
            }
        };
    }

    public static void main(String[] args) {
        new SpringApplication(FlowerCrm.class,CatalogAiTestSupport.class).run(args);
    }
}
