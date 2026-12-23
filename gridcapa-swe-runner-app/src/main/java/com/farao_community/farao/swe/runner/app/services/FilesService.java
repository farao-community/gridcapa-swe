/*
 * Copyright (c) 2022, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package com.farao_community.farao.swe.runner.app.services;

import com.farao_community.farao.gridcapa_swe_commons.dichotomy.DichotomyDirection;
import com.farao_community.farao.gridcapa_swe_commons.exception.SweInvalidDataException;
import com.farao_community.farao.gridcapa_swe_commons.hvdc.HvdcInformation;
import com.farao_community.farao.gridcapa_swe_commons.resource.ProcessType;
import com.farao_community.farao.swe.runner.api.resource.SweFileResource;
import com.farao_community.farao.swe.runner.api.resource.SweRequest;
import com.farao_community.farao.swe.runner.app.domain.CgmesFileType;
import com.farao_community.farao.swe.runner.app.domain.SweData;
import com.farao_community.farao.swe.runner.app.domain.SweTaskParameters;
import com.powsybl.iidm.network.Network;
import com.powsybl.openrao.data.crac.api.Crac;
import com.powsybl.openrao.data.crac.io.cim.craccreator.CimCracCreationContext;
import com.powsybl.openrao.raoapi.parameters.RaoParameters;
import org.apache.commons.io.FileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;

/**
 * @author Theo Pascoli {@literal <theo.pascoli at rte-france.com>}
 */
@Service
public class FilesService {
    private static final Logger LOGGER = LoggerFactory.getLogger(FilesService.class);

    private static final String CRAC_CIM_CRAC_CREATION_PARAMETERS_PT_ES_IDCC_JSON = "/crac/CimCracCreationParameters_PT-ES_IDCC.json";
    private static final String CRAC_CIM_CRAC_CREATION_PARAMETERS_PT_ES_D2CC_JSON = "/crac/CimCracCreationParameters_PT-ES_D2CC.json";
    private static final String CRAC_CIM_CRAC_CREATION_PARAMETERS_FR_ES_IDCC_JSON = "/crac/CimCracCreationParameters_FR-ES_IDCC.json";
    private static final String CRAC_CIM_CRAC_CREATION_PARAMETERS_FR_ES_D2CC_JSON = "/crac/CimCracCreationParameters_FR-ES_D2CC.json";
    private static final String TEMP_BOUNDARY_FILE = "tmp_boundaries_";

    private final NetworkService networkService;
    private final FileImporter fileImporter;
    private final FileExporter fileExporter;
    private final RaoParametersService raoParametersService;

    public FilesService(NetworkService networkImporter, FileImporter fileImporter, FileExporter fileExporter, RaoParametersService raoParametersService) {
        this.networkService = networkImporter;
        this.fileImporter = fileImporter;
        this.fileExporter = fileExporter;
        this.raoParametersService = raoParametersService;
    }

    public SweData importFiles(final SweRequest sweRequest, final SweTaskParameters sweTaskParameters) {
        final OffsetDateTime targetProcessDateTime = sweRequest.getTargetProcessDateTime();
        final Network mergedNetwork = networkService.importMergedNetwork(sweRequest);
        final List<HvdcInformation> hvdcInformationList = networkService.getHvdcInformationFromNetwork(mergedNetwork);
        networkService.addHvdcAndPstToNetwork(mergedNetwork);
        fileExporter.saveMergedNetworkWithHvdc(mergedNetwork, targetProcessDateTime);

        final Network networkEsFr = networkService.loadNetworkFromMinio(targetProcessDateTime);
        final Network networkFrEs = networkService.loadNetworkFromMinio(targetProcessDateTime);
        final Network networkEsPt = networkService.loadNetworkFromMinio(targetProcessDateTime);
        final Network networkPtEs = networkService.loadNetworkFromMinio(targetProcessDateTime);
        final String cracCreationParamFrEs = sweRequest.getProcessType().equals(ProcessType.D2CC) ? CRAC_CIM_CRAC_CREATION_PARAMETERS_FR_ES_D2CC_JSON : CRAC_CIM_CRAC_CREATION_PARAMETERS_FR_ES_IDCC_JSON;
        final String cracCreationParamEsPt = sweRequest.getProcessType().equals(ProcessType.D2CC) ? CRAC_CIM_CRAC_CREATION_PARAMETERS_PT_ES_D2CC_JSON : CRAC_CIM_CRAC_CREATION_PARAMETERS_PT_ES_IDCC_JSON;
        final CimCracCreationContext cracCreationContextFrEs = fileImporter.importCracFromCimCracAndNetwork(sweRequest.getCrac(), targetProcessDateTime, networkEsFr, cracCreationParamFrEs, sweTaskParameters);
        final CimCracCreationContext cracCreationContextEsPt = fileImporter.importCracFromCimCracAndNetwork(sweRequest.getCrac(), targetProcessDateTime, networkEsPt, cracCreationParamEsPt, sweTaskParameters);
        final Crac cracFrEs = cracCreationContextFrEs.getCrac();
        final Crac cracEsPt = cracCreationContextEsPt.getCrac();
        final String jsonCracPathFrEs = fileExporter.saveCracInJsonFormat(cracFrEs, "cracFrEs.json", targetProcessDateTime, sweRequest.getProcessType());
        final String jsonCracPathEsPt = fileExporter.saveCracInJsonFormat(cracEsPt, "cracEsPt.json", targetProcessDateTime, sweRequest.getProcessType());
        final RaoParameters raoParameters = raoParametersService.createSweRaoParameters(sweTaskParameters);
        final String raoParametersEsFrUrl = fileExporter.saveRaoParameters(raoParameters, targetProcessDateTime, sweRequest.getProcessType(), DichotomyDirection.ES_FR);
        final String raoParametersEsPtUrl = fileExporter.saveRaoParameters(raoParameters, targetProcessDateTime, sweRequest.getProcessType(), DichotomyDirection.ES_PT);
        final EnumMap<CgmesFileType, SweFileResource> mapCgmesInputFiles = fillMapCgmesInputFiles(sweRequest);
        final List<SweFileResource> boundariesFiles = List.of(sweRequest.getBoundaryEq(), sweRequest.getBoundaryTp());

        return new SweData(sweRequest.getId(), sweRequest.getCurrentRunId(), sweRequest.getTargetProcessDateTime(),
                sweRequest.getProcessType(), networkEsFr, networkFrEs, networkEsPt, networkPtEs, cracCreationContextFrEs,
                cracCreationContextEsPt, sweRequest.getGlsk().getUrl(), jsonCracPathEsPt, jsonCracPathFrEs,
                raoParametersEsFrUrl, raoParametersEsPtUrl, hvdcInformationList, mapCgmesInputFiles, boundariesFiles);
    }

    private EnumMap<CgmesFileType, SweFileResource> fillMapCgmesInputFiles(final SweRequest sweRequest) {
        final EnumMap<CgmesFileType, SweFileResource> mapCgmesInputFiles = new EnumMap<>(CgmesFileType.class);
        mapCgmesInputFiles.put(CgmesFileType.CORESO_SV, sweRequest.getCoresoSv());
        mapCgmesInputFiles.put(CgmesFileType.RTE_SSH, sweRequest.getRteSsh());
        mapCgmesInputFiles.put(CgmesFileType.RTE_EQ, sweRequest.getRteEq());
        mapCgmesInputFiles.put(CgmesFileType.RTE_TP, sweRequest.getRteTp());
        mapCgmesInputFiles.put(CgmesFileType.REE_SSH, sweRequest.getReeSsh());
        mapCgmesInputFiles.put(CgmesFileType.REE_EQ, sweRequest.getReeEq());
        mapCgmesInputFiles.put(CgmesFileType.REE_TP, sweRequest.getReeTp());
        mapCgmesInputFiles.put(CgmesFileType.REN_SSH, sweRequest.getRenSsh());
        mapCgmesInputFiles.put(CgmesFileType.REN_EQ, sweRequest.getRenEq());
        mapCgmesInputFiles.put(CgmesFileType.REN_TP, sweRequest.getRenTp());
        return mapCgmesInputFiles;
    }

    public static Path createTemporaryBoundariesDirectory(final List<SweFileResource> sweFileResources) {
        try {
            final Path tempDirectory = Files.createTempDirectory(
                    TEMP_BOUNDARY_FILE,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")) // Sonar - safe use of publicly writable directories
            );

            LOGGER.info("Copying boundaries to temporary directory: {}", tempDirectory);
            for (final SweFileResource file : sweFileResources) {
                final InputStream inputStream = new URI(file.getUrl()).toURL().openStream();
                final File srcFile = new File(tempDirectory.toAbsolutePath() + File.separator + file.getFilename());
                FileUtils.copyInputStreamToFile(inputStream, srcFile);
            }

            return tempDirectory.toAbsolutePath();
        } catch (IOException | URISyntaxException | IllegalArgumentException e) {
            throw new SweInvalidDataException("Error creating boundaries temporary zip file", e);
        }
    }

    public static void deleteTemporaryBoundariesDirectoryIfExists(final Path tempDirectory) throws IOException {
        if (tempDirectory == null) {
            return;
        }

        LOGGER.info("Deleting temporary boundaries directory: {}", tempDirectory);
        FileUtils.deleteDirectory(tempDirectory.toFile());
    }
}
