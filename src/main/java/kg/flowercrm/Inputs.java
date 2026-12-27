package kg.flowercrm;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class Inputs {
    private Inputs() {}
    static ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST,message); }
    static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Запись не найдена."); }
    static String value(String s, int max) {
        String v = s == null ? "" : s.strip();
        if (v.length()>max) throw bad("Текст слишком длинный.");
        return v;
    }
    static String required(String s, int max, String error) {
        String v = value(s,max);
        if (v.isEmpty()) throw bad(error);
        return v;
    }
    static int count(Integer n, int min, int max) {
        if (n==null || n<min || n>max) throw bad("Проверьте количество.");
        return n;
    }
    static BigDecimal money(BigDecimal n, boolean positive, boolean small) {
        BigDecimal limit = new BigDecimal(small ? "100000000" : "10000000000");
        if (n==null || n.signum()<0 || (positive && n.signum()==0) || n.compareTo(limit)>=0 || n.stripTrailingZeros().scale()>2)
            throw bad("Проверьте сумму. Допустимо не более двух знаков после запятой.");
        return n;
    }
    static UUID key(UUID k) {
        if (k==null) throw bad("Обновите форму: отсутствует идентификатор операции.");
        return k;
    }
    static String choice(String v, String... choices) {
        if (!Arrays.asList(choices).contains(v)) throw bad("Выберите допустимое значение.");
        return v;
    }
    static String phone(String s) {
        String v = required(s,50,"Укажите телефон.");
        if (!v.matches("\\+?[0-9 ()\\-.]+")) throw bad("Проверьте номер телефона.");
        v = v.replaceAll("[ ()\\-.]", "");
        if (v.startsWith("00")) v = "+" + v.substring(2);
        else if (v.length()==10 && v.startsWith("0")) v = "+996" + v.substring(1);
        else if (v.length()==9 && !v.startsWith("+") && !v.startsWith("0")) v = "+996" + v;
        else if (v.length()==12 && v.startsWith("996")) v = "+" + v;
        if (!v.matches("\\+[1-9][0-9]{6,14}") || (v.startsWith("+996") && !v.matches("\\+996[1-9][0-9]{8}")))
            throw bad("Укажите международный или местный номер Кыргызстана.");
        return v;
    }
    static String search(String s) {
        return value(s,100).toLowerCase(Locale.ROOT).replace("!","!!").replace("%","!%").replace("_","!_");
    }
    static String password(String value) {
        if (value==null || value.length()<12 || value.getBytes(StandardCharsets.UTF_8).length>72)
            throw bad("Пароль должен быть от 12 символов до 72 байт.");
        return value;
    }
    static long identifier(Long id) { if (id==null || id<1) throw bad("Выберите запись из списка."); return id; }
    static int offset(int page) { return Math.min(10000,Math.max(0,page))*25; }
}
