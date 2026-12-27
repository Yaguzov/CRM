package kg.flowercrm;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

@Component
class Database {
    static final ZoneId SHOP_ZONE = ZoneId.of("Asia/Bishkek");
    private final JdbcTemplate jdbc;
    Database(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    void lockShop() { jdbc.queryForObject("select id from shops where id=1 for update",Integer.class); }
    List<Map<String,Object>> all(String sql,Object... args) {
        var rows=jdbc.queryForList(sql,args);
        for(var row:rows) row.replaceAll((key,value)->{
            if(value instanceof java.sql.Date date) return date.toLocalDate();
            if(value instanceof java.sql.Timestamp time) return time.toInstant();
            return value;
        });
        return rows;
    }
    Optional<Map<String,Object>> first(String sql,Object... args) { return all(sql,args).stream().findFirst(); }
    Map<String,Object> one(String sql,Object... args) { return first(sql,args).orElseThrow(Inputs::missing); }
    long insert(String sql,Object... args) { return jdbc.queryForObject(sql+" returning id",Long.class,args); }
    void write(String sql,Object... args) { jdbc.update(sql,args); }
    void update(String sql,Object... args) { if (jdbc.update(sql,args)==0) throw Inputs.missing(); }
    static LocalDate today() { return LocalDate.now(SHOP_ZONE); }
    static BigDecimal decimal(Map<String,Object> m,String key) { return (BigDecimal)m.get(key); }
    static long id(Map<String,Object> m,String key) { return ((Number)m.get(key)).longValue(); }
}
