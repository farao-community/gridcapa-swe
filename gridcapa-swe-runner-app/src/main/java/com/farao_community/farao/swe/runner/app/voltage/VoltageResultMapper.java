/*
 * Copyright (c) 2024, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package com.farao_community.farao.swe.runner.app.voltage;

import com.farao_community.farao.swe.runner.app.voltage.json.VoltageCheckConstraintElement;
import com.farao_community.farao.swe.runner.app.voltage.json.VoltageCheckResult;
import com.powsybl.openrao.commons.PhysicalParameter;
import com.powsybl.openrao.commons.Unit;
import com.powsybl.openrao.data.crac.api.Crac;
import com.powsybl.openrao.data.crac.api.Instant;
import com.powsybl.openrao.data.raoresult.api.RaoResult;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * @author Marc Schwitzguébel {@literal <marc.schwitzguebel at rte-france.com>}
 */
@Component
public class VoltageResultMapper {

    public VoltageCheckResult mapVoltageResult(final RaoResult voltageMonitoringResult,
                                               final Crac crac) {
        final List<VoltageCheckConstraintElement> constraintElements = crac.getVoltageCnecs()
                .stream()
                .filter(voltageCnec -> voltageCnec.getState().getInstant().isCurative())
                .filter(voltageCnec -> voltageMonitoringResult.getMargin(voltageCnec.getState().getInstant(), voltageCnec, Unit.KILOVOLT) < 0)
                .map(voltageCnec -> {
                    final Instant instant = voltageCnec.getState().getInstant();
                    final String contingency = voltageCnec.getState().getContingency().get().getId();
                    return new VoltageCheckConstraintElement(
                            voltageCnec.getNetworkElementId(),
                            instant.getKind().toString(),
                            contingency,
                            voltageMonitoringResult.getMinVoltage(instant, voltageCnec, Unit.KILOVOLT),
                            voltageMonitoringResult.getMaxVoltage(instant, voltageCnec, Unit.KILOVOLT),
                            voltageCnec.getLowerBound(Unit.KILOVOLT).orElse(null),
                            voltageCnec.getUpperBound(Unit.KILOVOLT).orElse(null));
                })
                .toList();
        return new VoltageCheckResult(voltageMonitoringResult.isSecure(PhysicalParameter.VOLTAGE), constraintElements);
    }
}
