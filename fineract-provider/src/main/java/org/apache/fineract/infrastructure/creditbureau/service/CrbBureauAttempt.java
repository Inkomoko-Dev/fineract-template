/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.infrastructure.creditbureau.service;

import org.apache.fineract.infrastructure.creditbureau.data.CrbRequestType;

public final class CrbBureauAttempt {

    private final CrbRequestType type;
    private final Long loanId;
    private final Long clientId;
    private Long id;
    private boolean answered;
    private boolean finished;

    CrbBureauAttempt(CrbRequestType type, Long loanId, Long clientId) {
        this.type = type;
        this.loanId = loanId;
        this.clientId = clientId;
    }

    public CrbRequestType getType() {
        return type;
    }

    public Long getLoanId() {
        return loanId;
    }

    public Long getClientId() {
        return clientId;
    }

    public Long getId() {
        return id;
    }

    void sent(Long attemptId) {
        this.id = attemptId;
    }

    boolean isSent() {
        return id != null;
    }

    void answered() {
        this.answered = true;
    }

    boolean isAnswered() {
        return answered;
    }

    void finished() {
        this.finished = true;
    }

    boolean isFinished() {
        return finished;
    }
}
