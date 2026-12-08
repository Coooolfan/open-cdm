/*
 * Copyright 2026 杭州开云集致科技有限公司
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.clougence.clouddm.worker.component.resource.ds;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import com.clougence.clouddm.api.sidecar.session.drivers.DriverRef;
import com.clougence.clouddm.api.sidecar.session.drivers.DriverUtils;
import com.clougence.clouddm.base.metadata.ds.DataSourceConfig;
import com.clougence.clouddm.base.metadata.ds.DataSourceType;
import com.clougence.clouddm.platform.plugin.DsPluginInfo;
import com.clougence.clouddm.platform.plugin.PluginManager;
import com.clougence.clouddm.platform.plugin.info.LeasedDsFactory;
import com.clougence.clouddm.sdk.execute.dsconf.SslConfig;
import com.clougence.clouddm.sdk.execute.resource.DsResourceManager;
import com.clougence.clouddm.worker.component.resource.file.SslConfigManager;
import com.clougence.drivers.DriverLoader;
import com.clougence.drivers.DriverVersion;
import com.clougence.drivers.DsConfigKeys;
import com.clougence.drivers.DsObject;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public abstract class AbstractDsResourceManager implements DsResourceManager {

    @Resource
    private SslConfigManager                 sslConfigManager;
    private final Map<String, AtomicInteger> resourceCounter = new HashMap<>();
    private final Map<String, Integer>       resourceLimited = new HashMap<>();

    @Override
    public <C extends DataSourceConfig, T extends AutoCloseable> DsObject<T> requestResource(C dsConfig) throws Exception {
        DriverLoader driverLoader = PluginManager.driverLoader();
        DriverRef driverRef = DriverUtils.parseDriverRef(dsConfig.getDriverVersion());
        DriverVersion driverVersion = driverLoader.findDriver(driverRef.getDriverFamily(), driverRef.getDriverVersion());
        if (driverVersion == null) {
            String msg = "dsType '" + dsConfig.getDataSourceType() + "', driverVersion '" + dsConfig.getDriverVersion() + "'";
            throw new RuntimeException(msg + ", no matching Driver exists.");
        }
        driverLoader.refreshDriverVersion(driverVersion);
        if (!driverVersion.isPrepared()) {
            String msg = "dsType '" + dsConfig.getDataSourceType() + "', driverVersion '" + dsConfig.getDriverVersion() + "'";
            throw new RuntimeException(msg + ", Driver resource is not prepared.");
        }

        final String dsId = dsConfig.getInstanceId();
        DsPluginInfo pluginInfo = PluginManager.findDsPlugin(dsConfig.getDataSourceType());
        if (pluginInfo == null) {
            throw new UnsupportedOperationException("no plugin found for dsType '" + dsConfig.getDataSourceType() + "'.");
        }

        final AtomicInteger counter;
        synchronized (this) {
            Integer limit = this.resourceLimited.get(dsId);
            if (limit == null) {
                limit = getMaxConnections(dsConfig);
                log.info("requestResource '" + dsId + "' limit is " + limit);
                this.resourceLimited.put(dsId, limit);
                this.resourceCounter.put(dsId, new AtomicInteger(0));
            }
            counter = this.resourceCounter.get(dsId);
            if (limit > 0 && counter.get() >= limit) {
                throw new IndexOutOfBoundsException("the ds '" + dsId + "' usage reached " + counter.get() + "/" + limit);
            }
            counter.incrementAndGet();
        }

        try (LeasedDsFactory<?> dsFactory = pluginInfo.createDriver(driverRef.getDriverFamily(), driverRef.getDriverVersion())) {
            Properties properties = dsConfig.asDriverProperties();
            validateConnectionProperties(dsConfig.getDataSourceType(), properties);
            properties.setProperty(DsConfigKeys.CLIENT_NAME.getConfigKey(), "CloudDM Client");
            DsObject<T> apply = (DsObject<T>) dsFactory.create(properties);
            apply.addCloseListener(() -> doClose(dsId, counter));
            return apply;
        } catch (Exception e) {
            this.doClose(dsId, counter);
            throw e;
        }
    }

    private void validateConnectionProperties(DataSourceType dsType, Properties properties) {
        if (properties == null) {
            return;
        }

        String defaultDatabase = properties.getProperty(DsConfigKeys.DEFAULT_DATABASE.getConfigKey());
        if (dsType == DataSourceType.Db2 || dsType == DataSourceType.Db2Fori) {
            validateJdbcSegment(defaultDatabase, "?&#;:");
        } else {
            validateJdbcSegment(defaultDatabase, "?&#;");
        }
        // Other datasources interpolate target db/instance/service into JDBC URLs via these keys instead of DEFAULT_DATABASE.
        validateJdbcSegment(properties.getProperty(DsConfigKeys.DEFAULT_SCHEMA.getConfigKey()), "?&#;");
        validateJdbcSegment(properties.getProperty(DsConfigKeys.MSSQL_INSTANCE_NAME.getConfigKey()), "?&#;");
        validateJdbcSegment(properties.getProperty(DsConfigKeys.ORA_SID.getConfigKey()), "?&#;()");
        validateJdbcSegment(properties.getProperty(DsConfigKeys.ORA_SERVICE_NAME.getConfigKey()), "?&#;()");
        validateJdbcSegment(properties.getProperty(DsConfigKeys.ORA_PDB.getConfigKey()), "?&#;()");
        validateJdbcSegment(properties.getProperty(DsConfigKeys.ORA_TNS_NAME.getConfigKey()), "?&#;()");

        if (dsType == DataSourceType.MaxCompute || dsType == DataSourceType.Valkey) {
            validateJdbcSegment(properties.getProperty(DsConfigKeys.HOST.getConfigKey()), "?&#;");
        } else if (dsType == DataSourceType.Redis) {
            // Redis cluster endpoints separate multiple hosts with ';'.
            validateJdbcSegment(properties.getProperty(DsConfigKeys.HOST.getConfigKey()), "?&#");
        }
    }

    private void validateJdbcSegment(String value, String forbiddenChars) {
        if (value == null || value.isEmpty()) {
            return;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (forbiddenChars.indexOf(c) >= 0 || Character.isWhitespace(c) || Character.isISOControl(c)) {
                throw new IllegalArgumentException("Invalid connection parameter.");
            }
        }
    }

    private synchronized void doClose(String dsId, AtomicInteger counter) {
        if (counter.decrementAndGet() == 0) {
            this.resourceLimited.remove(dsId);
            this.resourceCounter.remove(dsId);
        }
    }

    protected int getMaxConnections(DataSourceConfig dsConfig) {
        return this.isTask() ? dsConfig.getExportMaxConnections() : dsConfig.getOnlineMaxConnections();
    }

    @Override
    public SslConfig fetchSslConfig(DataSourceConfig config) throws IOException {
        return this.sslConfigManager.fetch(config);
    }
}
