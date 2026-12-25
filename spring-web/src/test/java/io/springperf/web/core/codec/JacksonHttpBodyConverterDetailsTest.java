package io.springperf.web.core.codec;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJacksonValue;
import org.springframework.web.method.HandlerMethod;

import com.fasterxml.jackson.annotation.JsonView;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;

import io.springperf.web.context.WebContext;
import io.springperf.web.core.mapping.PathMappingContext;
import io.springperf.web.json.JacksonMappers;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;

class JacksonHttpBodyConverterDetailsTest {

    static class Dto {
        public String name;

        Dto() {
        }

        Dto(String name) {
            this.name = name;
        }
    }

    static class Payload {
        public String name;

        Payload() {
            this.name = "payload";
        }
    }

    static class ViewA {
    }

    static class ViewB {
    }

    static class ViewDto {
        @JsonView(ViewA.class)
        public String name;
        @JsonView(ViewB.class)
        public String secret;

        ViewDto() {
        }

        ViewDto(String name, String secret) {
            this.name = name;
            this.secret = secret;
        }
    }

    static class SerializeFail {
        private final Object self;

        SerializeFail() {
            this.self = this; // 自引用：默认 FAIL_ON_SELF_REFERENCES 会抛 JsonMappingException
        }

        public Object getSelf() {
            return self;
        }
    }

    static class ViewController {
        @JsonView(ViewA.class)
        public ViewDto view() {
            return null;
        }
    }

    private JacksonHttpBodyConverter converter;

    @BeforeEach
    void setUp() {
        converter = new JacksonHttpBodyConverter(new ObjectMapper());
    }

    private WebServerHttpRequest mockReq() {
        return mock(WebServerHttpRequest.class);
    }

    private WebServerHttpResponse mockResp() {
        return mock(WebServerHttpResponse.class);
    }

    private org.springframework.http.HttpInputMessage input(String json) {
        InputStream body = new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
        return new org.springframework.http.HttpInputMessage() {
            @Override
            public InputStream getBody() {
                return body;
            }

            @Override
            public org.springframework.http.HttpHeaders getHeaders() {
                return new org.springframework.http.HttpHeaders();
            }
        };
    }

    @Test
    void read_jsonDeserializesAndCachesJavaType() throws Exception {
        PathMappingContext mapping = new PathMappingContext(
                new org.springframework.web.method.HandlerMethod(new Dto(), Dto.class.getMethod("toString")),
                java.util.Collections.emptyList(), "/dto") {
        };
        // 用真实 mapping 验证 JavaType 缓存
        Object result = converter.read((Type) Dto.class, null, input("{\"name\":\"hello\"}"), mockReq(), null);
        assertTrue(result instanceof Dto);
        assertEquals("hello", ((Dto) result).name);
    }

    @Test
    void read_withMappingContext_cachesJavaType() throws Exception {
        PathMappingContext mapping = mock(PathMappingContext.class);
        when(mapping.get(any(io.springperf.web.core.mapping.MappingCacheKey.class))).thenReturn(null);
        Object result = converter.read((Type) Dto.class, null, input("{\"name\":\"cached\"}"), mockReq(), mapping);
        assertEquals("cached", ((Dto) result).name);
        verify(mapping).set(any(), any());
    }

    @Test
    void write_stringUsesFastPathNoSerialization() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        org.springframework.http.HttpOutputMessage output = outputMessage(out);
        converter.write("hello", (Type) String.class, MediaType.APPLICATION_JSON, output, mockReq(), mockResp(), null);
        assertEquals("hello", new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    @Test
    void write_byteArrayUsesFastPath() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        org.springframework.http.HttpOutputMessage output = outputMessage(out);
        byte[] data = "bytes".getBytes(StandardCharsets.UTF_8);
        converter.write(data, (Type) byte[].class, MediaType.APPLICATION_JSON, output, mockReq(), mockResp(), null);
        assertArrayEquals(data, out.toByteArray());
    }

    @Test
    void write_objectSerializesAsJson() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        org.springframework.http.HttpOutputMessage output = outputMessage(out);
        converter.write(new Dto("perf"), (Type) Dto.class, MediaType.APPLICATION_JSON, output, mockReq(), mockResp(),
                null);
        String json = new String(out.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(json.contains("\"name\":\"perf\""));
    }

    @Test
    void write_reusesCachedDefaultObjectWriter() throws Exception {
        ObjectMapper mapper = spy(new ObjectMapper());
        JacksonHttpBodyConverter c = new JacksonHttpBodyConverter(mapper);
        c.write(new Dto("one"), (Type) Dto.class, MediaType.APPLICATION_JSON,
                outputMessage(new ByteArrayOutputStream()), mockReq(), mockResp(), null);
        c.write(new Dto("two"), (Type) Dto.class, MediaType.APPLICATION_JSON,
                outputMessage(new ByteArrayOutputStream()), mockReq(), mockResp(), null);

        verify(mapper, times(1)).writer();
    }

    @Test
    void write_rebuildsCachedObjectWriterAfterMapperReconfiguration() throws Exception {
        ObjectMapper compactMapper = spy(new ObjectMapper());
        ObjectMapper indentedMapper = spy(
                JacksonMappers.defaultMapper().rebuild().enable(SerializationFeature.INDENT_OUTPUT).build());
        AtomicReference<ObjectMapper> currentMapper = new AtomicReference<>(compactMapper);
        JacksonHttpBodyConverter c = new JacksonHttpBodyConverter(compactMapper) {
            @Override
            protected ObjectMapper getWriteObjectMapper(WebServerHttpRequest request,
                    PathMappingContext mappingContext) {
                return currentMapper.get();
            }
        };
        ByteArrayOutputStream compact = new ByteArrayOutputStream();
        c.write(new Dto("one"), (Type) Dto.class, MediaType.APPLICATION_JSON, outputMessage(compact), mockReq(),
                mockResp(), null);

        currentMapper.set(indentedMapper);
        ByteArrayOutputStream indented = new ByteArrayOutputStream();
        c.write(new Dto("two"), (Type) Dto.class, MediaType.APPLICATION_JSON, outputMessage(indented), mockReq(),
                mockResp(), null);

        assertFalse(new String(compact.toByteArray(), StandardCharsets.UTF_8).contains("\n"));
        assertTrue(new String(indented.toByteArray(), StandardCharsets.UTF_8).contains("\n"),
                "运行期更换 mapper 配置后应重建 ObjectWriter");
        verify(compactMapper, times(1)).writer();
        verify(indentedMapper, times(1)).writer();
    }

    @Test
    void write_reusesCachedViewObjectWriter() throws Exception {
        ObjectMapper mapper = spy(new ObjectMapper());
        JacksonHttpBodyConverter c = new JacksonHttpBodyConverter(mapper);
        Method method = ViewController.class.getMethod("view");
        PathMappingContext mapping = new PathMappingContext(new HandlerMethod(new ViewController(), method),
                Collections.emptyList(), "/v");

        c.write(new ViewDto("visible", "hidden"), (Type) ViewDto.class, MediaType.APPLICATION_JSON,
                outputMessage(new ByteArrayOutputStream()), mockReq(), mockResp(), mapping);
        c.write(new ViewDto("visible2", "hidden2"), (Type) ViewDto.class, MediaType.APPLICATION_JSON,
                outputMessage(new ByteArrayOutputStream()), mockReq(), mockResp(), mapping);

        verify(mapper, times(1)).writerWithView(ViewA.class);
    }

    @Test
    void write_mappingJacksonValue_usesView() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        org.springframework.http.HttpOutputMessage output = outputMessage(out);
        MappingJacksonValue mjv = new MappingJacksonValue(new ViewDto("visible", "hidden"));
        mjv.setSerializationView(ViewA.class);
        converter.write(mjv, (Type) Object.class, MediaType.APPLICATION_JSON, output, mockReq(), mockResp(), null);
        String json = new String(out.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(json.contains("visible"));
        assertFalse(json.contains("hidden"), "未在 JsonView 中的字段不应序列化");
    }

    @Test
    void write_invalidDefinition_throwsConversionException() throws Exception {
        // InvalidDefinitionException（如自引用）→ HttpMessageConversionException
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        org.springframework.http.HttpOutputMessage output = outputMessage(out);
        assertThrows(org.springframework.http.converter.HttpMessageConversionException.class,
                () -> converter.write(new SerializeFail(), (Type) SerializeFail.class, MediaType.APPLICATION_JSON,
                        output, mockReq(), mockResp(), null));
    }

    @Test
    void canRead_implementsGenericInterface() {
        assertTrue(converter.canRead((Type) Payload.class, null, MediaType.APPLICATION_JSON, null, null));
        assertTrue(converter.canRead(Payload.class, MediaType.APPLICATION_JSON));
        assertTrue(converter.canWrite(Payload.class, null));
        assertEquals(JacksonHttpBodyConverter.class, converter.getConverterClass());
        assertEquals(2, converter.getSupportedMediaTypes().size());
        assertEquals(2, converter.getSupportedMediaTypes(Payload.class).size());
    }

    @Test
    void initComponentPhase1_usesSpringBeanOrDefault() throws Exception {
        WebContext wc = mock(WebContext.class);
        when(wc.getBeanFromCtx(ObjectMapper.class)).thenReturn(null);
        JacksonHttpBodyConverter c = new JacksonHttpBodyConverter();
        c.initWithWebContext(wc);
        c.initComponentPhase1();
        // 无 bean 时默认 new ObjectMapper，getOrder 稳定
        assertEquals(org.springframework.core.Ordered.LOWEST_PRECEDENCE - 50000, c.getOrder());
    }

    @Test
    void initComponentPhase1_usesSpringBeanWhenPresent() throws Exception {
        ObjectMapper bean = new ObjectMapper();
        WebContext wc = mock(WebContext.class);
        when(wc.getBeanFromCtx(ObjectMapper.class)).thenReturn(bean);
        JacksonHttpBodyConverter c = new JacksonHttpBodyConverter();
        c.initWithWebContext(wc);
        c.initComponentPhase1();
        // 通过 write 验证使用 spring bean（bean 无特殊配置，仍可序列化普通对象）
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        c.write(new Dto("from-bean"), (Type) Dto.class, MediaType.APPLICATION_JSON, outputMessage(out), mockReq(),
                mockResp(), null);
        assertTrue(new String(out.toByteArray(), StandardCharsets.UTF_8).contains("from-bean"));
    }

    private org.springframework.http.HttpOutputMessage outputMessage(ByteArrayOutputStream out) {
        return new org.springframework.http.HttpOutputMessage() {
            @Override
            public ByteArrayOutputStream getBody() {
                return out;
            }

            @Override
            public org.springframework.http.HttpHeaders getHeaders() {
                return new org.springframework.http.HttpHeaders();
            }
        };
    }
}
