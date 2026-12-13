package com.diagramio.domain.collab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diagramio.domain.collab.DiagramOperation.Add;
import com.diagramio.domain.collab.DiagramOperation.Kind;
import com.diagramio.domain.collab.DiagramOperation.Remove;
import com.diagramio.domain.collab.DiagramOperation.Update;
import com.diagramio.domain.exception.InvalidInputException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DiagramOperationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void parsesEveryOperationAndWritesItBackUnchanged() throws Exception {
        String ops = """
                [{"op":"node.add","node":{"id":"n7","label":"Order","x":10}},
                 {"op":"node.update","id":"n7","set":{"x":320},"unset":["color"]},
                 {"op":"node.remove","id":"n3"},
                 {"op":"edge.add","edge":{"id":"e9","source":"n7","target":"n2"}},
                 {"op":"edge.update","id":"e9","set":{"label":"1..*"}},
                 {"op":"edge.remove","id":"e9"}]""";

        List<DiagramOperation> parsed = DiagramOperation.parseAll(MAPPER.readTree(ops), 10);

        assertThat(parsed).hasSize(6);
        assertThat(parsed.get(0)).isInstanceOf(Add.class).extracting(DiagramOperation::kind).isEqualTo(Kind.NODE);
        assertThat(parsed.get(1)).isInstanceOfSatisfying(Update.class, update -> {
            assertThat(update.id()).isEqualTo("n7");
            assertThat(update.set().get("x").intValue()).isEqualTo(320);
            assertThat(update.unset()).containsExactly("color");
        });
        assertThat(parsed.get(2)).isEqualTo(new Remove(Kind.NODE, "n3"));
        assertThat(parsed.get(3).name()).isEqualTo("edge.add");
        assertThat(parsed.get(3).id()).isEqualTo("e9");
        assertThat(OperationBatch.of(parsed).json()).isEqualTo(MAPPER.readTree(ops).toString());
        assertThat(OperationBatch.of(parsed).operations()).isEqualTo(parsed);
    }

    @Test
    void operationsAreImmutable() throws Exception {
        JsonNode json = MAPPER.readTree("{\"op\":\"node.add\",\"node\":{\"id\":\"n1\",\"x\":1}}");
        Add add = (Add) DiagramOperation.parse(json, 0);

        ((com.fasterxml.jackson.databind.node.ObjectNode) json.get("node")).put("x", 99);
        add.element().put("x", 42);

        assertThat(add.element().get("x").intValue()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "[]",
            "\"node.add\"",
            "{\"op\":\"node.rename\",\"id\":\"n1\"}",
            "{\"op\":\"node.add\"}",
            "{\"op\":\"node.add\",\"node\":{\"label\":\"no id\"}}",
            "{\"op\":\"node.add\",\"node\":{\"id\":7}}",
            "{\"op\":\"node.add\",\"node\":{\"id\":\"  \"}}",
            "{\"op\":\"node.add\",\"node\":{\"id\":\"n1\"},\"extra\":true}",
            "{\"op\":\"edge.add\",\"edge\":{\"id\":\"e1\",\"source\":\"n1\"}}",
            "{\"op\":\"node.update\",\"id\":\"n1\"}",
            "{\"op\":\"node.update\",\"id\":\"n1\",\"set\":{}}",
            "{\"op\":\"node.update\",\"id\":\"n1\",\"set\":[1]}",
            "{\"op\":\"node.update\",\"id\":\"n1\",\"set\":{\"id\":\"n2\"}}",
            "{\"op\":\"node.update\",\"id\":\"n1\",\"unset\":[\"id\"]}",
            "{\"op\":\"node.update\",\"id\":\"n1\",\"unset\":[1]}",
            "{\"op\":\"node.update\",\"id\":\"n1\",\"set\":{\"x\":1},\"unset\":[\"x\"]}",
            "{\"op\":\"edge.update\",\"id\":\"e1\",\"unset\":[\"source\"]}",
            "{\"op\":\"edge.update\",\"id\":\"e1\",\"set\":{\"target\":5}}",
            "{\"op\":\"edge.update\",\"id\":\"e1\",\"set\":{\"source\":\"n2\"}}",
            "{\"op\":\"node.remove\"}",
            "{\"op\":\"node.remove\",\"id\":\"n1\",\"cascade\":false}"})
    void malformedOperationIsRejectedWithItsIndex(String op) throws Exception {
        JsonNode ops = MAPPER.readTree("[{\"op\":\"node.remove\",\"id\":\"ok\"}," + op + "]");

        assertThatThrownBy(() -> DiagramOperation.parseAll(ops, 10))
                .isInstanceOf(InvalidInputException.class)
                .hasMessageStartingWith("ops[1]: ");
    }

    @Test
    void tooLongIdIsRejected() throws Exception {
        String id = "n".repeat(DiagramOperation.MAX_ID_LENGTH + 1);
        JsonNode ops = MAPPER.readTree("[{\"op\":\"node.remove\",\"id\":\"" + id + "\"}]");

        assertThatThrownBy(() -> DiagramOperation.parseAll(ops, 10)).isInstanceOf(InvalidInputException.class);
    }

    @Test
    void batchMustBeANonEmptyArrayWithinTheLimit() throws Exception {
        assertThatThrownBy(() -> DiagramOperation.parseAll(null, 10)).isInstanceOf(InvalidInputException.class);
        assertThatThrownBy(() -> DiagramOperation.parseAll(MAPPER.readTree("[]"), 10))
                .isInstanceOf(InvalidInputException.class);
        assertThatThrownBy(() -> DiagramOperation.parseAll(MAPPER.readTree("{\"op\":\"node.remove\"}"), 10))
                .isInstanceOf(InvalidInputException.class);
        JsonNode three = MAPPER.readTree("[{\"op\":\"node.remove\",\"id\":\"a\"},{\"op\":\"node.remove\",\"id\":\"b\"},"
                + "{\"op\":\"node.remove\",\"id\":\"c\"}]");
        assertThatThrownBy(() -> DiagramOperation.parseAll(three, 2))
                .isInstanceOf(InvalidInputException.class)
                .hasMessageContaining("more than 2");
        assertThat(DiagramOperation.parseAll(three, 3)).hasSize(3);
    }
}
