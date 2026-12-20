package io.springperf.web.view.freemarker;

import freemarker.ext.util.WrapperTemplateModel;
import freemarker.template.AdapterTemplateModel;
import freemarker.template.MapKeyValuePairIterator;
import freemarker.template.ObjectWrapper;
import freemarker.template.SimpleCollection;
import freemarker.template.TemplateCollectionModel;
import freemarker.template.TemplateHashModelEx2;
import freemarker.template.TemplateModel;
import freemarker.template.TemplateModelException;
import freemarker.template.TemplateModelWithAPISupport;
import freemarker.template.utility.ObjectWrapperWithAPISupport;

import java.io.Serializable;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;

/**
 * 轻量 Map 根 dataModel 适配：实现 {@link TemplateHashModelEx2}，让 {@code Template#createProcessingEnvironment} 直接使用该对象，跳过
 * {@code DefaultObjectWrapper#wrap} → {@code DefaultMapAdapter} 的每请求包装路径。
 * <p>
 * 语义对齐 FreeMarker {@code DefaultMapAdapter}：值经 {@link ObjectWrapper#wrap(Object)} 延迟包装（{@link TemplateModel} 直通）、 单字符
 * key 在非 {@link SortedMap} 下支持 {@link Character} 键回退、显式 null 值按 ObjectWrapper 的 wrap(null) 结果处理， 并支持
 * {@code ?keys}/{@code ?values}/{@code ?size}/键值对遍历与 {@code ?api}。
 * </p>
 */
final class MapTemplateHashModel implements TemplateHashModelEx2, AdapterTemplateModel, WrapperTemplateModel,
        TemplateModelWithAPISupport, Serializable {

    private static final long serialVersionUID = 1L;

    private final Map<String, ?> model;
    private final ObjectWrapper objectWrapper;

    MapTemplateHashModel(Map<String, ?> model, ObjectWrapper objectWrapper) {
        this.model = model != null ? model : Collections.emptyMap();
        this.objectWrapper = Objects.requireNonNull(objectWrapper, "objectWrapper");
    }

    @Override
    public TemplateModel get(String key) throws TemplateModelException {
        Map<?, ?> anyKeyModel = model;
        Object value;
        try {
            value = anyKeyModel.get(key);
        } catch (ClassCastException | NullPointerException ex) {
            throw new TemplateModelException("Failed to get Map entry with String key '" + key + "'", ex);
        }
        if (value != null) {
            return objectWrapper.wrap(value);
        }
        boolean containsKey = anyKeyModel.containsKey(key);
        if (key != null && key.length() == 1 && !(model instanceof SortedMap)) {
            Character charKey = Character.valueOf(key.charAt(0));
            try {
                Object charValue = anyKeyModel.get(charKey);
                if (charValue != null) {
                    return objectWrapper.wrap(charValue);
                }
                containsKey = containsKey || anyKeyModel.containsKey(charKey);
            } catch (ClassCastException | NullPointerException ex) {
                throw new TemplateModelException("Failed to get Map entry with Character key '" + charKey + "'", ex);
            }
        }
        if (!containsKey) {
            return null;
        }
        // 与 DefaultMapAdapter 一致：key 存在但值为 null 时由 ObjectWrapper#wrap(null) 决定是否返回占位模型
        return objectWrapper.wrap(null);
    }

    @Override
    public boolean isEmpty() {
        return model.isEmpty();
    }

    @Override
    public int size() {
        return model.size();
    }

    @Override
    public TemplateCollectionModel keys() {
        return new SimpleCollection(model.keySet(), objectWrapper);
    }

    @Override
    public TemplateCollectionModel values() {
        return new SimpleCollection(model.values(), objectWrapper);
    }

    @Override
    public KeyValuePairIterator keyValuePairIterator() {
        return new MapKeyValuePairIterator(model, objectWrapper);
    }

    @Override
    public Object getAdaptedObject(Class<?> hint) {
        return model;
    }

    @Override
    public Object getWrappedObject() {
        return model;
    }

    @Override
    public TemplateModel getAPI() throws TemplateModelException {
        if (!(objectWrapper instanceof ObjectWrapperWithAPISupport)) {
            throw new TemplateModelException(
                    "ObjectWrapper " + objectWrapper.getClass().getName() + " does not support ?api");
        }
        return ((ObjectWrapperWithAPISupport) objectWrapper).wrapAsAPI(model);
    }
}
