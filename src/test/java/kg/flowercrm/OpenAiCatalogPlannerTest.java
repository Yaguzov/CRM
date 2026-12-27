package kg.flowercrm;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OpenAiCatalogPlannerTest {
    @Test void postsOnlyInputAndSchemaAndParsesModel() {
        var b=RestClient.builder().baseUrl("https://api.openai.com");
        var mock=MockRestServiceServer.bindTo(b).build();
        var mapper=JsonMapper.builder().build();
        var planner=new OpenAiCatalogPlanner(b.build(),mapper,"test-key","model-test");
        var fields=new LinkedHashMap<String,Object>();
        for(var k:List.of("name","sku","category","unit","threshold","active"))fields.put(k,null);
        fields.put("intent","UPDATE_PRODUCT");fields.put("target","R-01");fields.put("price",120);
        var reply=mapper.writeValueAsString(Map.of("choices",List.of(Map.of("finish_reason","stop",
            "message",Map.of("content",mapper.writeValueAsString(fields))))));
        mock.expect(requestTo("https://api.openai.com/v1/chat/completions"))
            .andExpect(header("Authorization","Bearer test-key"))
            .andExpect(jsonPath("$.messages[1].content").value("Поставь цену"))
            .andExpect(jsonPath("$.messages.length()").value(2))
            .andExpect(jsonPath("$.response_format.json_schema.strict").value(true))
            .andExpect(jsonPath("$.store").value(false))
            .andRespond(withSuccess(reply,MediaType.APPLICATION_JSON));
        var cmd=planner.interpret("Поставь цену");
        assertThat(cmd.intent()).isEqualTo(CatalogAiPlanner.Intent.UPDATE_PRODUCT);
        assertThat(cmd.price()).isEqualByComparingTo("120");
        mock.verify();
    }

    @Test void invalidReplyIsNotDisclosedAndMissingKeyMakesNoRequest() {
        var b=RestClient.builder().baseUrl("https://api.openai.com");
        var mock=MockRestServiceServer.bindTo(b).build();
        var mapper=JsonMapper.builder().build();
        var disabled=new OpenAiCatalogPlanner(b.build(),mapper,"","model-test");
        assertThat(disabled.enabled()).isFalse();
        assertThatThrownBy(()->disabled.interpret("Never sent")).isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("503");
        var enabled=new OpenAiCatalogPlanner(b.build(),mapper,"test-key","model-test");
        mock.expect(requestTo("https://api.openai.com/v1/chat/completions"))
            .andRespond(withSuccess("{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"not valid\"}}]}",MediaType.APPLICATION_JSON));
        assertThatThrownBy(()->enabled.interpret("Unreadable response")).isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("502").hasMessageNotContaining("not valid");
        mock.verify();
    }
}
