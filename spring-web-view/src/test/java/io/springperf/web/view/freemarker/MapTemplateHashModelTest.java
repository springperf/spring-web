package io.springperf.web.view.freemarker;

import freemarker.template.Configuration;
import freemarker.template.DefaultObjectWrapper;
import freemarker.template.ObjectWrapper;
import freemarker.template.TemplateBooleanModel;
import freemarker.template.TemplateCollectionModel;
import freemarker.template.TemplateHashModelEx2;
import freemarker.template.TemplateModel;
import freemarker.template.TemplateModelIterator;
import freemarker.template.TemplateModelException;
import freemarker.template.TemplateScalarModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

class MapTemplateHashModelTest {

    private final ObjectWrapper wrapper = new DefaultObjectWrapper(Configuration.VERSION_2_3_32);

    @Test
    void get_wrapsValuesAndPreservesTemplateModelsAndNullSemantics() throws Exception {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("name", "Perf");
        model.put("flag", TemplateBooleanModel.TRUE);
        model.put("nullable", null);
        MapTemplateHashModel hash = new MapTemplateHashModel(model, wrapper);

        TemplateModel name = hash.get("name");
        assertInstanceOf(TemplateScalarModel.class, name);
        assertEquals("Perf", ((TemplateScalarModel) name).getAsString());
        assertSame(TemplateBooleanModel.TRUE, hash.get("flag"));
        assertNull(hash.get("missing"));
        assertNull(hash.get("nullable"));
    }

    @Test
    void get_singleCharKeyFallsBackToCharacterKeyOnNonSortedMap() throws Exception {
        Map<Object, Object> raw = new LinkedHashMap<>();
        raw.put("a", null);
        raw.put('a', "charValue");
        raw.put("b", "stringValue");
        raw.put('b', "charB");
        @SuppressWarnings({ "rawtypes", "unchecked" })
        MapTemplateHashModel hash = new MapTemplateHashModel((Map) raw, wrapper);

        assertEquals("charValue", ((TemplateScalarModel) hash.get("a")).getAsString());
        assertEquals("stringValue", ((TemplateScalarModel) hash.get("b")).getAsString(),
                "String key 命中时不得回退到 Character key");
    }

    @Test
    void get_singleCharKeyOnSortedMapDoesNotTryCharacterKey() throws Exception {
        TreeMap<String, Object> sorted = new TreeMap<>();
        sorted.put("c", null);
        MapTemplateHashModel hash = new MapTemplateHashModel(sorted, wrapper);

        assertNull(hash.get("c"));
    }

    @Test
    void collectionViewsAndIterators_matchMapContents() throws Exception {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("b", "2");
        model.put("a", "1");
        MapTemplateHashModel hash = new MapTemplateHashModel(model, wrapper);

        assertFalse(hash.isEmpty());
        assertEquals(2, hash.size());
        assertEquals(Arrays.asList("b", "a"), collectScalars(hash.keys()));
        assertEquals(Arrays.asList("2", "1"), collectScalars(hash.values()));

        List<String> pairs = new ArrayList<>();
        TemplateHashModelEx2.KeyValuePairIterator iterator = hash.keyValuePairIterator();
        while (iterator.hasNext()) {
            TemplateHashModelEx2.KeyValuePair pair = iterator.next();
            pairs.add(((TemplateScalarModel) pair.getKey()).getAsString() + "="
                    + ((TemplateScalarModel) pair.getValue()).getAsString());
        }
        assertEquals(Arrays.asList("b=2", "a=1"), pairs);
    }

    @Test
    void wrappedAdaptedAndApiObjects_exposeModelAndWrapperResult() throws Exception {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("name", "Perf");
        MapTemplateHashModel hash = new MapTemplateHashModel(model, wrapper);

        assertSame(model, hash.getWrappedObject());
        assertSame(model, hash.getAdaptedObject(Map.class));
        assertNotNull(hash.getAPI());
    }

    @Test
    void getApi_whenWrapperHasNoApiSupport_throwsTemplateModelException() {
        ObjectWrapper unsupported = new ObjectWrapper() {
            @Override
            public TemplateModel wrap(Object obj) {
                return null;
            }
        };
        MapTemplateHashModel hash = new MapTemplateHashModel(Collections.singletonMap("name", "Perf"),
                unsupported);
        assertThrows(TemplateModelException.class, hash::getAPI);
    }

    @Test
    void nullModel_isTreatedAsEmpty() throws Exception {
        MapTemplateHashModel hash = new MapTemplateHashModel(null, wrapper);
        assertTrue(hash.isEmpty());
        assertEquals(0, hash.size());
        assertNull(hash.get("missing"));
    }

    private static List<String> collectScalars(TemplateCollectionModel collection) throws Exception {
        List<String> result = new ArrayList<>();
        TemplateModelIterator iterator = collection.iterator();
        while (iterator.hasNext()) {
            result.add(((TemplateScalarModel) iterator.next()).getAsString());
        }
        return result;
    }
}
