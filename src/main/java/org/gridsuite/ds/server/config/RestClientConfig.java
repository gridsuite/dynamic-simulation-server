/**
 * Copyright (c) 2024, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package org.gridsuite.ds.server.config;

import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.powsybl.commons.report.ReportNodeJsonModule;
import com.powsybl.dynamicsimulation.json.DynamicSimulationParametersJsonModule;
import com.powsybl.timeseries.json.TimeSeriesJsonModule;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.client.RestClient;

/**
 * This class is taken from org/gridsuite/study/server/RestTemplateConfig.java
 * to configure only dynamic-simulation related serialization modules
 *
 * @author Thang PHAM <quyet-thang.pham at rte-france.com>
 */
@Configuration
public class RestClientConfig {
    @Bean
    public RestClient restClient(RestClient.Builder restClientBuilder) {
        return restClientBuilder.configureMessageConverters(convertersBuilder ->
            convertersBuilder.configureMessageConvertersList(messageConverters -> {
                //find and replace Jackson message converter with our own
                for (int i = 0; i < messageConverters.size(); i++) {
                    final HttpMessageConverter<?> httpMessageConverter = messageConverters.get(i);
                    if (httpMessageConverter instanceof MappingJackson2HttpMessageConverter) {
                        messageConverters.set(i, mappingJackson2HttpMessageConverter());
                    }
                }
            })
        ).build();
    }

    private MappingJackson2HttpMessageConverter mappingJackson2HttpMessageConverter() {
        MappingJackson2HttpMessageConverter converter = new MappingJackson2HttpMessageConverter();
        converter.setObjectMapper(objectMapper());
        return converter;
    }

    private ObjectMapper createObjectMapper() {
        var objectMapper = Jackson2ObjectMapperBuilder.json()
                .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .featuresToEnable(
                        MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS,
                        // Keep exact field names like 'fNormTol', 'hMin' instead of 'fnormTol', 'hmin'.
                        // Verify naming behavior with Jackson 3 and remove this configuration if no longer needed.
                        MapperFeature.FIX_FIELD_NAME_UPPER_CASE_PREFIX)
                .build();
        objectMapper.registerModule(new DynamicSimulationParametersJsonModule());
        objectMapper.registerModule(new ReportNodeJsonModule());
        objectMapper.registerModule(new TimeSeriesJsonModule());
        return objectMapper;
    }

    @Bean
    public ObjectMapper objectMapper() {
        return createObjectMapper();
    }
}
