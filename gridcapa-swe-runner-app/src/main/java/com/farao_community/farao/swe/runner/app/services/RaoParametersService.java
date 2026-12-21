/*
 * Copyright (c) 2026, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */

package com.farao_community.farao.swe.runner.app.services;

import com.farao_community.farao.swe.runner.app.domain.SweTaskParameters;
import com.powsybl.commons.report.ReportNode;
import com.powsybl.openrao.raoapi.parameters.RaoParameters;
import com.powsybl.openrao.raoapi.parameters.extensions.OpenRaoSearchTreeParameters;
import com.powsybl.openrao.raoapi.parameters.extensions.SecondPreventiveRaoParameters;
import org.springframework.stereotype.Service;

@Service
public class RaoParametersService {

    public RaoParameters createRaoParameters(final SweTaskParameters sweTaskParameters) {
        return getSweRaoParameters(sweTaskParameters);
    }

    public RaoParameters getSweRaoParameters(final SweTaskParameters sweTaskParameters) {
        final RaoParameters raoParameters = RaoParameters.load(ReportNode.NO_OP);
        if (sweTaskParameters.isSecondPreventiveRaoDisabled() && raoParameters.hasExtension(OpenRaoSearchTreeParameters.class)) {
            raoParameters.getExtension(OpenRaoSearchTreeParameters.class).getSecondPreventiveRaoParameters().setExecutionCondition(SecondPreventiveRaoParameters.ExecutionCondition.DISABLED);
        }
        return raoParameters;
    }
}
