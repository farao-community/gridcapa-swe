/*
 * Copyright (c) 2023, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package com.farao_community.farao.swe.runner.app.dichotomy;

import com.farao_community.farao.dichotomy.api.NetworkValidator;
import com.farao_community.farao.dichotomy.api.exceptions.RaoFailureException;
import com.farao_community.farao.dichotomy.api.exceptions.RaoInterruptionException;
import com.farao_community.farao.dichotomy.api.exceptions.ValidationException;
import com.farao_community.farao.dichotomy.api.results.DichotomyStepResult;
import com.farao_community.farao.dichotomy.api.utils.ContingenciesLoggerUtil;
import com.farao_community.farao.gridcapa_swe_commons.dichotomy.DichotomyDirection;
import com.farao_community.farao.gridcapa_swe_commons.exception.SweInvalidDataException;
import com.farao_community.farao.gridcapa_swe_commons.loadflow.LoadFlowUtil;
import com.farao_community.farao.pstregulation.PstRegulation;
import com.farao_community.farao.rao_runner.api.resource.AbstractRaoResponse;
import com.farao_community.farao.rao_runner.api.resource.RaoFailureResponse;
import com.farao_community.farao.rao_runner.api.resource.RaoRequest;
import com.farao_community.farao.rao_runner.api.resource.RaoSuccessResponse;
import com.farao_community.farao.rao_runner.starter.RaoRunnerClient;
import com.farao_community.farao.swe.runner.app.configurations.PstConfiguration;
import com.farao_community.farao.swe.runner.app.domain.SweData;
import com.farao_community.farao.swe.runner.app.domain.SweDichotomyValidationData;
import com.farao_community.farao.swe.runner.app.domain.SweTaskParameters;
import com.farao_community.farao.swe.runner.app.services.FileExporter;
import com.farao_community.farao.swe.runner.app.services.FileImporter;
import com.farao_community.farao.swe.runner.app.services.RaoParametersService;
import com.powsybl.iidm.network.Network;
import com.powsybl.loadflow.LoadFlow;
import com.powsybl.openrao.commons.PhysicalParameter;
import com.powsybl.openrao.commons.Unit;
import com.powsybl.openrao.data.crac.api.Crac;
import com.powsybl.openrao.data.raoresult.api.ComputationStatus;
import com.powsybl.openrao.data.raoresult.api.RaoResult;
import com.powsybl.openrao.monitoring.MonitoringInput;
import com.powsybl.openrao.monitoring.angle.AngleMonitoring;
import com.powsybl.openrao.raoapi.parameters.RaoParameters;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * @author Theo Pascoli {@literal <theo.pascoli at rte-france.com>}
 */
public class RaoValidator implements NetworkValidator<SweDichotomyValidationData> {
    private static final Logger LOGGER = LoggerFactory.getLogger(RaoValidator.class);

    private final Logger businessLogger;

    private final FileExporter fileExporter;
    private final FileImporter fileImporter;
    private final RaoParametersService raoParametersService;
    private final RaoRunnerClient raoRunnerClient;
    private final SweData sweData;
    private final DichotomyDirection direction;
    private final boolean runAngleCheck;
    private final SweTaskParameters sweTaskParameters;
    private int variantCounter = 0;
    private static final String REGION = "SWE";
    private static final String MINIO_SEPARATOR = "/";
    private final Map<String, String> pstsToRegulate;

    public RaoValidator(final FileExporter fileExporter,
                        final FileImporter fileImporter,
                        final RaoParametersService raoParametersService,
                        final RaoRunnerClient raoRunnerClient,
                        final SweData sweData,
                        final DichotomyDirection direction,
                        final boolean runAngleCheck,
                        final Logger businessLogger,
                        final SweTaskParameters sweTaskParameters,
                        final PstConfiguration pstConfiguration) {
        this.fileExporter = fileExporter;
        this.fileImporter = fileImporter;
        this.raoParametersService = raoParametersService;
        this.raoRunnerClient = raoRunnerClient;
        this.sweData = sweData;
        this.direction = direction;
        this.runAngleCheck = runAngleCheck;
        this.businessLogger = businessLogger;
        this.sweTaskParameters = sweTaskParameters;
        this.pstsToRegulate = pstConfiguration.getPstsToRegulate().stream()
                .collect(Collectors.toMap(
                        PstConfiguration.PstToRegulate::pstId,
                        PstConfiguration.PstToRegulate::monitoredLineId
                ));
    }

    @Override
    public DichotomyStepResult<SweDichotomyValidationData> validateNetwork(final Network network,
                                                                           final DichotomyStepResult<SweDichotomyValidationData> lastDichotomyStepResult) throws ValidationException, RaoFailureException, RaoInterruptionException {
        final String scaledNetworkDirPath = generateScaledNetworkDirPath(network);
        final String scaledNetworkVariantId = network.getVariantManager().getWorkingVariantId();
        final String scaledNetworkName = scaledNetworkVariantId + ".xiidm";
        final String networkPresignedUrl = fileExporter.saveNetworkInArtifact(network, scaledNetworkDirPath + scaledNetworkName, "", sweData.getTimestamp(), sweData.getProcessType());
        final RaoRequest raoRequest = buildRaoRequest(networkPresignedUrl, scaledNetworkDirPath);
        try {
            LOGGER.info("[{}] : RAO request sent: {}", direction, raoRequest);
            final AbstractRaoResponse abstractRaoResponse = raoRunnerClient.runRao(raoRequest);
            LOGGER.info("[{}] : RAO response received: {}", direction, abstractRaoResponse);
            if (abstractRaoResponse.isRaoFailed()) {
                final RaoFailureResponse failureResponse = (RaoFailureResponse) abstractRaoResponse;
                businessLogger.error("RAO computation failed: {}", failureResponse.getErrorMessage());
                throw new RaoFailureException(failureResponse.getErrorMessage());
            }

            final RaoSuccessResponse raoResponse = (RaoSuccessResponse) abstractRaoResponse;
            if (raoResponse.isInterrupted()) {
                throw new RaoInterruptionException("RAO computation stopped due to soft interruption request");
            }

            ContingenciesLoggerUtil.logContingencies(raoResponse.getRaoResultFileUrl(), businessLogger);

            final RaoResult raoResult = fileImporter.importRaoResult(
                    raoResponse.getRaoResultFileUrl(),
                    fileImporter.importCracFromJson(raoResponse.getCracFileUrl(), network)
            );
            final RaoParameters raoParameters = raoParametersService.createSweRaoParameters(sweTaskParameters);
            if (this.runAngleCheck && isPortugalInDirection() && raoResult.isSecure(PhysicalParameter.FLOW)) {
                return runAngleMonitoring(network, raoResult, raoParameters, raoResponse);
            } else if (!isPortugalInDirection()) {
                final DichotomyStepResult<SweDichotomyValidationData> raoResultWithPstRegulation = runPstRegulation(
                        network, scaledNetworkVariantId, raoResult, raoResponse, raoParameters
                );
                if (raoResultWithPstRegulation != null) {
                    return raoResultWithPstRegulation;
                }
            }
            return DichotomyStepResult.fromNetworkValidationResult(raoResult, new SweDichotomyValidationData(raoResponse, SweDichotomyValidationData.AngleMonitoringStatus.NONE));
        } catch (RuntimeException e) {
            throw new ValidationException("RAO run failed", e);
        }
    }

    private DichotomyStepResult<SweDichotomyValidationData> runPstRegulation(final Network network,
                                                                             final String scaledNetworkVariantId,
                                                                             final RaoResult raoResult,
                                                                             final RaoSuccessResponse raoResponse,
                                                                             final RaoParameters raoParameters) {
        try {
            final Crac crac = sweData.getCracFrEs().getCrac();
            network.getVariantManager().setWorkingVariant(scaledNetworkVariantId);
            final RaoResult raoResultWithPstRegulation = PstRegulation.regulatePsts(
                    network, crac, raoResult, raoParameters, pstsToRegulate, businessLogger
            );
            return DichotomyStepResult.fromNetworkValidationResult(raoResultWithPstRegulation, new SweDichotomyValidationData(raoResponse, SweDichotomyValidationData.AngleMonitoringStatus.NONE));
        } catch (final Exception e) {
            businessLogger.warn("PST Regulation failed", e);
        }
        return null;
    }

    private DichotomyStepResult<SweDichotomyValidationData> runAngleMonitoring(final Network network,
                                                                               final RaoResult raoResult,
                                                                               final RaoParameters raoParameters,
                                                                               final RaoSuccessResponse raoResponse) {
        final Crac crac = sweData.getCracEsPt().getCrac();
        final MonitoringInput input = MonitoringInput.buildWithAngle(network, crac, raoResult, fileImporter.importCimGlskDocument(sweData.getGlskUrl()).getZonalScalable(network, sweData.getTimestamp().toInstant())).build();
        final RaoResult raoResultWithAngleMonitoring = AngleMonitoring.runAndUpdateRaoResult(
                LoadFlow.find().getName(),
                raoParameters,
                LoadFlowUtil.getMdcCompliantComputationManager(),
                4,
                input);
        if (ComputationStatus.FAILURE == raoResultWithAngleMonitoring.getComputationStatus() || null == raoResultWithAngleMonitoring.getComputationStatus()) {
            businessLogger.warn("Angle monitoring result is failure");
            return DichotomyStepResult.fromNetworkValidationResult(
                    raoResultWithAngleMonitoring, new SweDichotomyValidationData(
                            raoResponse,
                            SweDichotomyValidationData.AngleMonitoringStatus.FAILURE
                    ),
                    false
            );
        } else if (raoResultWithAngleMonitoring.isSecure(PhysicalParameter.ANGLE, PhysicalParameter.FLOW)) {
            businessLogger.info("Angle monitoring result is secure");
            return DichotomyStepResult.fromNetworkValidationResult(
                    raoResultWithAngleMonitoring, new SweDichotomyValidationData(
                            raoResponse,
                            SweDichotomyValidationData.AngleMonitoringStatus.SECURE
                    ),
                    true
            );
        } else {
            businessLogger.info("Angle monitoring result is unsecure");
            crac.getAngleCnecs().forEach(
                    angleCnec -> {
                        if (raoResultWithAngleMonitoring.getMargin(crac.getLastInstant(), angleCnec, Unit.DEGREE) < 0) {
                            businessLogger.info("Angle {}'s value is {} degrees", angleCnec.getName(), raoResultWithAngleMonitoring.getAngle(crac.getLastInstant(), angleCnec, Unit.DEGREE));
                        }
                    });

            return DichotomyStepResult.fromNetworkValidationResult(
                    raoResultWithAngleMonitoring, new SweDichotomyValidationData(
                            raoResponse,
                            SweDichotomyValidationData.AngleMonitoringStatus.UNSECURE
                    ),
                    false
            );
        }
    }

    private RaoRequest buildRaoRequest(final String networkPresignedUrl, final String scaledNetworkDirPath) {
        final String resultsDestination = REGION + MINIO_SEPARATOR + sweData.getProcessType() + MINIO_SEPARATOR + scaledNetworkDirPath;
        final String raoParametersUrl = getMatchingRaoParametersUrl(direction);
        return new RaoRequest.RaoRequestBuilder()
                .withId(sweData.getId())
                .withRunId(sweData.getRunId())
                .withNetworkFileUrl(networkPresignedUrl)
                .withCracFileUrl(getMatchingCracPath(direction, sweData))
                .withRaoParametersFileUrl(raoParametersUrl)
                .withResultsDestination(resultsDestination)
                .withEventPrefix(direction.getDashName())
                .build();
    }

    private String generateScaledNetworkDirPath(final Network network) {
        final String basePath = fileExporter.makeDestinationDichotomyPath(sweData.getTimestamp(), FileExporter.FileKind.ARTIFACTS, direction);
        final String variantName = network.getVariantManager().getWorkingVariantId();
        return String.format("%s/%s-%s/", basePath, ++variantCounter, variantName);
    }

    private String getMatchingCracPath(final DichotomyDirection direction, final SweData sweData) {
        if (direction.equals(DichotomyDirection.ES_FR) || direction.equals(DichotomyDirection.FR_ES)) {
            return sweData.getJsonCracPathFrEs();
        } else if (direction.equals(DichotomyDirection.ES_PT) || direction.equals(DichotomyDirection.PT_ES)) {
            return sweData.getJsonCracPathEsPt();
        }
        throw new SweInvalidDataException("Unknown direction");
    }

    private String getMatchingRaoParametersUrl(final DichotomyDirection direction) {
        if (direction.equals(DichotomyDirection.ES_FR) || direction.equals(DichotomyDirection.FR_ES)) {
            return sweData.getRaoParametersEsFrUrl();
        } else if (direction.equals(DichotomyDirection.ES_PT) || direction.equals(DichotomyDirection.PT_ES)) {
            return sweData.getRaoParametersEsPtUrl();
        }
        throw new SweInvalidDataException("Unknown direction");
    }

    private boolean isPortugalInDirection() {
        return direction == DichotomyDirection.ES_PT || direction == DichotomyDirection.PT_ES;
    }
}
