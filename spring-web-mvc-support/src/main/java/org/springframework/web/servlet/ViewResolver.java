/*
 * Copyright 2002-2018 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.springframework.web.servlet;

import org.springframework.lang.Nullable;

import java.util.Locale;

/**
 * Spring MVC {@code ViewResolver} 的镜像接口，供 {@code WebMvcConfigurer#configureViewResolvers} 使用。 由
 * {@code SpringViewResolverAdapter} 适配为框架原生视图解析器。
 */
@Deprecated
public interface ViewResolver {

    /** 解析视图名；返回 {@code null} 表示不处理该视图名，交由后续解析器继续。 */
    @Nullable
    View resolveViewName(String viewName, Locale locale) throws Exception;
}
