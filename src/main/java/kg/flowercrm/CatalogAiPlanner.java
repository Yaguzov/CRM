package kg.flowercrm;

import java.math.BigDecimal;

interface CatalogAiPlanner {
    enum Intent { FIND_PRODUCTS, LIST_CATEGORIES, CREATE_PRODUCT, UPDATE_PRODUCT, CREATE_CATEGORY, RENAME_CATEGORY, UNSUPPORTED }

    record Command(Intent intent, String target, String name, String sku, String category, String unit,
                   BigDecimal price, Integer threshold, Boolean active) {}

    boolean enabled();
    Command interpret(String message);
}
