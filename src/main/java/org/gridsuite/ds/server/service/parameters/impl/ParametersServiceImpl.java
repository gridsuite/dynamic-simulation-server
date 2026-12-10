/**
 * Copyright (c) 2022, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package org.gridsuite.ds.server.service.parameters.impl;

import com.powsybl.commons.PowsyblException;
import com.powsybl.commons.exceptions.UncheckedXmlStreamException;
import com.powsybl.dynamicsimulation.DynamicSimulationParameters;
import com.powsybl.dynamicsimulation.DynamicSimulationProvider;
import com.powsybl.dynawo.DynawoSimulationParameters;
import com.powsybl.dynawo.DynawoSimulationProvider;
import com.powsybl.dynawo.parameters.ParametersSet;
import com.powsybl.dynawo.suppliers.PropertyBuilder;
import com.powsybl.dynawo.suppliers.PropertyType;
import com.powsybl.dynawo.suppliers.SetGroupType;
import com.powsybl.dynawo.suppliers.dynamicmodels.DynamicModelConfig;
import com.powsybl.dynawo.suppliers.dynamicmodels.DynamicModelConfigs;
import com.powsybl.dynawo.suppliers.events.EventModelConfig;
import com.powsybl.dynawo.xml.ParametersXml;
import com.powsybl.iidm.network.Identifiable;
import com.powsybl.iidm.network.Network;
import com.powsybl.iidm.network.VariantManagerConstants;
import com.powsybl.network.store.client.NetworkStoreService;
import com.powsybl.network.store.client.PreloadingStrategy;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.gridsuite.computation.dto.ReportInfos;
import org.gridsuite.computation.error.ComputationException;
import org.gridsuite.ds.server.dto.DynamicSimulationParametersInfos;
import org.gridsuite.ds.server.dto.DynamicSimulationParametersValues;
import org.gridsuite.ds.server.dto.XmlSerializableParameter;
import org.gridsuite.ds.server.dto.curve.CurveInfos;
import org.gridsuite.ds.server.dto.dynamicmapping.InputMapping;
import org.gridsuite.ds.server.dto.dynamicmapping.ParameterFile;
import org.gridsuite.ds.server.dto.dynamicmapping.Rule;
import org.gridsuite.ds.server.dto.dynamicmapping.automata.Automaton;
import org.gridsuite.ds.server.dto.event.EventInfos;
import org.gridsuite.ds.server.dto.network.NetworkInfos;
import org.gridsuite.ds.server.dto.solver.SolverInfos;
import org.gridsuite.ds.server.entities.parameters.DynamicSimulationParametersEntity;
import org.gridsuite.ds.server.error.DynamicSimulationException;
import org.gridsuite.ds.server.repository.DynamicSimulationParametersRepository;
import org.gridsuite.ds.server.service.client.FilterClient;
import org.gridsuite.ds.server.service.client.dynamicmapping.DynamicMappingClient;
import org.gridsuite.ds.server.service.contexts.DynamicSimulationRunContext;
import org.gridsuite.ds.server.service.parameters.CurveGroovyGeneratorService;
import org.gridsuite.ds.server.service.parameters.ParameterUtils;
import org.gridsuite.ds.server.service.parameters.ParametersService;
import org.gridsuite.ds.server.utils.Utils;
import org.gridsuite.filter.dto.expertfilter.ExpertFilter;
import org.gridsuite.filter.dto.expertfilter.expertrule.CombinatorExpertRule;
import org.gridsuite.filter.utils.EquipmentType;
import org.gridsuite.filter.utils.expertfilter.CombinatorType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import javax.xml.stream.XMLStreamException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.gridsuite.computation.error.ComputationBusinessErrorCode.PARAMETERS_NOT_FOUND;
import static org.gridsuite.ds.server.dto.network.NetworkInfos.NETWORK_ID;
import static org.gridsuite.ds.server.error.DynamicSimulationBusinessErrorCode.*;

/**
 * @author Thang PHAM <quyet-thang.pham at rte-france.com>
 */
@Service
public class ParametersServiceImpl implements ParametersService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ParametersServiceImpl.class);
    public static final String FIELD_STATIC_ID = "staticId";
    public static final String MSG_PARAMETERS_UUID_NOT_FOUND = "Parameters uuid not found: ";

    private final DynamicSimulationParametersRepository dynamicSimulationParametersRepository;
    private final NetworkStoreService networkStoreService;
    private final CurveGroovyGeneratorService curveGroovyGeneratorService;
    private final DynamicMappingClient dynamicMappingClient;
    private final FilterClient filterClient;

    private final String defaultProvider;

    @Autowired
    public ParametersServiceImpl(DynamicSimulationParametersRepository dynamicSimulationParametersRepository,
                                 NetworkStoreService networkStoreService,
                                 CurveGroovyGeneratorService curveGroovyGeneratorService,
                                 DynamicMappingClient dynamicMappingClient,
                                 FilterClient filterClient,
                                 @Value("${dynamic-simulation.default-provider}") String defaultProvider) {
        this.dynamicSimulationParametersRepository = dynamicSimulationParametersRepository;
        this.networkStoreService = networkStoreService;
        this.curveGroovyGeneratorService = curveGroovyGeneratorService;
        this.dynamicMappingClient = dynamicMappingClient;
        this.filterClient = filterClient;
        this.defaultProvider = defaultProvider;
    }

    @Override
    public List<EventModelConfig> getEventModel(List<EventInfos> events) {
        if (CollectionUtils.isEmpty(events)) {
            return Collections.emptyList();
        }

        return events.stream().map(event ->
                        new EventModelConfig(
                                event.getEventType(),
                                event.getProperties().stream().map(Utils::convertProperty).filter(Objects::nonNull).toList()))
                .toList();
    }

    @Override
    public String getCurveModel(List<CurveInfos> curves) {
        String generatedGroovyCurves = curveGroovyGeneratorService.generate(curves != null ? curves : Collections.emptyList());
        LOGGER.info(generatedGroovyCurves);
        return generatedGroovyCurves;
    }

    private DynawoSimulationParameters getDynawoSimulationParameters(byte[] dynamicParams, DynamicSimulationParametersInfos inputParameters) {
        try {
            DynawoSimulationParameters dynawoSimulationParameters = new DynawoSimulationParameters();
            // --- MODEL PAR --- //
            List<ParametersSet> modelsParameters = !ArrayUtils.isEmpty(dynamicParams) ? ParametersXml.load(new ByteArrayInputStream(dynamicParams)) : List.of();
            dynawoSimulationParameters.setModelsParameters(modelsParameters);

            // --- SOLVER PAR --- //
            // solver from input parameter
            SolverInfos inputSolver = inputParameters.getSolvers().stream().filter(elem -> elem.getType() == inputParameters.getSolver()).findFirst().orElse(null);
            if (inputSolver != null) {
                ByteArrayOutputStream os = new ByteArrayOutputStream();
                XmlSerializableParameter.writeParameter(os, XmlSerializableParameter.PARAMETER_SET, inputSolver);
                ParametersSet solverParameters = ParametersXml.load(new ByteArrayInputStream(os.toByteArray()), inputSolver.getType().name());
                dynawoSimulationParameters.setSolverType(inputSolver.getType());
                dynawoSimulationParameters.setSolverParameters(solverParameters);
            }

            // --- NETWORK PAR --- //
            // network from input parameters
            NetworkInfos network = inputParameters.getNetwork();
            if (network != null) {
                ByteArrayOutputStream os = new ByteArrayOutputStream();
                XmlSerializableParameter.writeParameter(os, XmlSerializableParameter.PARAMETER_SET, network);
                ParametersSet networkParameters = ParametersXml.load(new ByteArrayInputStream(os.toByteArray()), NETWORK_ID);
                dynawoSimulationParameters.setNetworkParameters(networkParameters);
            }

            return dynawoSimulationParameters;
        } catch (XMLStreamException e) {
            throw new UncheckedXmlStreamException(e);
        }
    }

    @Override
    public DynamicSimulationParameters getDynamicSimulationParameters(byte[] dynamicParams, String provider, DynamicSimulationParametersInfos inputParameters) {
        DynamicSimulationParameters parameters = new DynamicSimulationParameters();

        // TODO: Powsybl side - create an explicit dependency to Dynawo class and keep dynamic simulation abstraction all over this micro service
        if (DynawoSimulationProvider.NAME.equals(provider)) {
            DynawoSimulationParameters dynawoSimulationParameters = getDynawoSimulationParameters(dynamicParams, inputParameters);

            // TODO : a bug in powsybl-dynawo while deserializing in dynamic security analysis server, TO REMOVE
            Set<DynawoSimulationParameters.SpecificLog> specificLogs = EnumSet.of(DynawoSimulationParameters.SpecificLog.NETWORK);
            dynawoSimulationParameters.setSpecificLogs(specificLogs);

            parameters.addExtension(DynawoSimulationParameters.class, dynawoSimulationParameters);
        }
        return parameters;
    }

    @Override
    public DynamicSimulationRunContext createRunContext(
            UUID networkUuid, String variantId, String receiver, ReportInfos reportInfos,
            String userId, UUID parametersUuid, List<EventInfos> events, boolean debug) {

        DynamicSimulationParametersInfos parametersInfos = doGetParameters(parametersUuid);
        DynamicSimulationRunContext runContext = DynamicSimulationRunContext.builder()
                .networkUuid(networkUuid)
                .variantId(variantId)
                .receiver(receiver)
                .reportInfos(reportInfos)
                .userId(userId)
                .parameters(parametersInfos)
                .debug(debug)
                .build();

        // set provider for run context
        String providerToUse = Optional.ofNullable(runContext.getParameters().getProvider()).orElse(defaultProvider);
        runContext.setProvider(providerToUse);

        // check provider
        if (DynamicSimulationProvider.findAll().stream()
                .noneMatch(elem -> Objects.equals(elem.getName(), runContext.getProvider()))) {
            throw new DynamicSimulationException(PROVIDER_NOT_FOUND, "Dynamic simulation provider not found: " + runContext.getProvider());
        }

        // set mapping for run context
        UUID mappingToUse = runContext.getParameters().getMappingId();
        runContext.setMappingId(mappingToUse);

        // check mapping
        if (runContext.getMappingId() == null) {
            throw new DynamicSimulationException(MAPPING_NOT_PROVIDED, "Dynamic simulation mapping not provided");
        }

        // set events for run context
        runContext.setEvents(events);

        return runContext;
    }

    @Override
    public DynamicModelConfigs getDynamicModel(InputMapping inputMapping, Network network) {
        if (inputMapping == null) {
            return new DynamicModelConfigs(Collections.emptyList());
        }

        List<DynamicModelConfig> dynamicModel = new ArrayList<>();

        // --- transform equipment rules to DynamicModelConfigs --- //
        List<Rule> allRules = inputMapping.rules();
        // grouping rules by equipment type
        Map<EquipmentType, List<Rule>> rulesByEquipmentTypeMap = allRules.stream().collect(Collectors.groupingBy(Rule::equipmentType));

        // Only last rule can have empty filter checking
        rulesByEquipmentTypeMap.forEach((equipmentType, rules) -> {
            Rule ruleWithEmptyFilter = rules.stream().filter(rule -> rule.filter() == null).findFirst().orElse(null);
            if (ruleWithEmptyFilter != null && rules.indexOf(ruleWithEmptyFilter) != (rules.size() - 1)) {
                throw new DynamicSimulationException(MAPPING_NOT_LAST_RULE_WITH_EMPTY_FILTER_ERROR,
                        "Only last rule can have empty filter", Map.of("equipmentType", equipmentType, "index", rules.indexOf(ruleWithEmptyFilter) + 1));
            }
        });

        // performing transformation
        rulesByEquipmentTypeMap.forEach((equipmentType, rules) -> {
            // accumulate matched equipment ids to compute otherwise case (last rule without filters)
            Set<String> matchedEquipmentIdsOfCurrentType = new TreeSet<>();

            dynamicModel.addAll(rules.stream().flatMap(rule -> getDynamicModelConfigStream(network, equipmentType, rule, matchedEquipmentIdsOfCurrentType)).toList());
        });

        // transform automatons to DynamicModelConfigs
        List<Automaton> automata = inputMapping.automata();
        dynamicModel.addAll(automata.stream().map(automaton ->
                new DynamicModelConfig(
                        automaton.model(),
                        automaton.setGroup(),
                        automaton.properties().stream().map(Utils::convertProperty).filter(Objects::nonNull).toList())
        ).toList());

        return new DynamicModelConfigs(dynamicModel);
    }

    private Stream<DynamicModelConfig> getDynamicModelConfigStream(Network network, EquipmentType equipmentType, Rule rule, Set<String> matchedEquipmentIdsOfCurrentType) {
        ExpertFilter filter = rule.filter();

        // otherwise case, create an expert filter with AND operator and empty rules to get all equipments of the same type
        if (filter == null) {
            filter = ExpertFilter.builder()
                    .equipmentType(equipmentType)
                    .rules(CombinatorExpertRule.builder().combinator(CombinatorType.AND).rules(List.of()).build())
                    .build();
        }

        List<Identifiable<?>> matchedEquipmentsOfCurrentRule = filter.toFilter(filterClient::getFilters).evaluate(network);

        // eliminate already matched equipments to avoid duplication
        if (!matchedEquipmentIdsOfCurrentType.isEmpty()) {
            matchedEquipmentsOfCurrentRule = matchedEquipmentsOfCurrentRule.stream().filter(elem -> !matchedEquipmentIdsOfCurrentType.contains(elem.getId())).toList();
        }

        matchedEquipmentIdsOfCurrentType.addAll(matchedEquipmentsOfCurrentRule.stream().map(Identifiable::getId).toList());

        return matchedEquipmentsOfCurrentRule.stream().map(equipment -> new DynamicModelConfig(
                rule.mappedModel(),
                rule.setGroup(),
                SetGroupType.valueOf(rule.groupType().name()),
                List.of(new PropertyBuilder()
                        .name(FIELD_STATIC_ID)
                        .value(equipment.getId())
                        .type(PropertyType.STRING)
                        .build())));
    }

    private DynamicSimulationParametersValues getParametersValues(DynamicSimulationParametersInfos parametersInfos, Network network) {
        if (parametersInfos.getMappingId() == null) {
            throw new DynamicSimulationException(MAPPING_NOT_PROVIDED, "Dynamic simulation mapping id not provided");
        }

        // get parameters file from dynamic mapping server
        ParameterFile parameterFile = dynamicMappingClient.exportParameters(parametersInfos.getMappingId());

        // get dynawo simulation parameters
        String parameterFileContent = parameterFile.fileContent();
        DynawoSimulationParameters dynawoSimulationParameters = getDynawoSimulationParameters(
                parameterFileContent.getBytes(StandardCharsets.UTF_8), parametersInfos);

        // get mapping then generate dynamic model configs
        InputMapping inputMapping = dynamicMappingClient.getMapping(parametersInfos.getMappingId());
        DynamicModelConfigs dynamicModel = getDynamicModel(inputMapping, network);

        return new DynamicSimulationParametersValues(dynamicModel, dynawoSimulationParameters);
    }

    private Network getNetwork(UUID networkUuid, String variantId) {
        try {
            Network network = networkStoreService.getNetwork(networkUuid, PreloadingStrategy.COLLECTION);
            String variant = StringUtils.isBlank(variantId) ? VariantManagerConstants.INITIAL_VARIANT_ID : variantId;
            network.getVariantManager().setWorkingVariant(variant);
            return network;
        } catch (PowsyblException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    @Override
    public DynamicModelConfigs getDynamicModel(UUID mappingId, UUID networkUuid, String variantId) {
        InputMapping inputMapping = dynamicMappingClient.getMapping(mappingId);
        Network network = getNetwork(networkUuid, variantId);

        return getDynamicModel(inputMapping, network);
    }

    @Override
    public DynamicSimulationParametersValues getParametersValues(UUID parametersUuid, UUID networkUuid, String variantId) {
        Network network = getNetwork(networkUuid, variantId);
        DynamicSimulationParametersInfos parametersInfos = doGetParameters(parametersUuid);

        return getParametersValues(parametersInfos, network);
    }

    // --- Dynamic simulation parameters related CRUD methods --- //

    @Override
    @Transactional(readOnly = true)
    public List<DynamicSimulationParametersInfos> getAllParameters() {
        return dynamicSimulationParametersRepository.findAll().stream()
                .map(paramsEntity -> paramsEntity.toDto(false))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public DynamicSimulationParametersInfos getParameters(UUID parametersUuid) {
        return doGetParameters(parametersUuid);
    }

    private DynamicSimulationParametersInfos doGetParameters(UUID parametersUuid) {
        DynamicSimulationParametersEntity entity = dynamicSimulationParametersRepository.findById(parametersUuid)
                .orElseThrow(() -> new ComputationException(PARAMETERS_NOT_FOUND, MSG_PARAMETERS_UUID_NOT_FOUND + parametersUuid));
        return entity.toDto(false);
    }

    @Override
    @Transactional(readOnly = true)
    public String getProvider(UUID parametersUuid) {
        return dynamicSimulationParametersRepository.findProviderById(parametersUuid)
                .orElseThrow(() -> new ComputationException(PARAMETERS_NOT_FOUND, MSG_PARAMETERS_UUID_NOT_FOUND + parametersUuid));
    }

    @Override
    @Transactional
    public UUID createParameters(DynamicSimulationParametersInfos parametersInfos) {
        return doCreateParameters(parametersInfos);
    }

    private UUID doCreateParameters(DynamicSimulationParametersInfos parametersInfos) {
        return dynamicSimulationParametersRepository.save(new DynamicSimulationParametersEntity(parametersInfos)).getId();
    }

    @Override
    @Transactional
    public UUID createDefaultParameters() {
        DynamicSimulationParametersInfos defaultParametersInfos = getDefaultParametersValues();
        return doCreateParameters(defaultParametersInfos);
    }

    private DynamicSimulationParametersInfos getDefaultParametersValues() {
        DynamicSimulationParametersInfos defaultConfigParameters = ParameterUtils.getDefaultParametersValues();
        defaultConfigParameters.setProvider(defaultProvider);
        return defaultConfigParameters;
    }

    @Override
    @Transactional
    public UUID duplicateParameters(UUID sourceParametersUuid) {
        DynamicSimulationParametersEntity entity = dynamicSimulationParametersRepository.findById(sourceParametersUuid)
                .orElseThrow(() -> new ComputationException(PARAMETERS_NOT_FOUND, MSG_PARAMETERS_UUID_NOT_FOUND + sourceParametersUuid));
        DynamicSimulationParametersInfos duplicatedParametersInfos = entity.toDto(true);
        return doCreateParameters(duplicatedParametersInfos);
    }

    @Override
    @Transactional
    public void updateParameters(UUID parametersUuid, DynamicSimulationParametersInfos parametersInfos) {
        DynamicSimulationParametersEntity entity = dynamicSimulationParametersRepository.findById(parametersUuid)
                .orElseThrow(() -> new ComputationException(PARAMETERS_NOT_FOUND, MSG_PARAMETERS_UUID_NOT_FOUND + parametersUuid));

        entity.update(parametersInfos);
    }

    @Override
    @Transactional
    public void resetParameters(UUID parametersUuid) {
        DynamicSimulationParametersEntity entity = dynamicSimulationParametersRepository.findById(parametersUuid)
                .orElseThrow(() -> new ComputationException(PARAMETERS_NOT_FOUND, MSG_PARAMETERS_UUID_NOT_FOUND + parametersUuid));
        entity.update(getDefaultParametersValues());
    }

    @Override
    @Transactional
    public void deleteParameters(UUID parametersUuid) {
        dynamicSimulationParametersRepository.deleteById(parametersUuid);
    }
}
