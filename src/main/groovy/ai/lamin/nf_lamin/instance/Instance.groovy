package ai.lamin.nf_lamin.instance

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import ai.lamin.lamin_api_client.ApiClient
import ai.lamin.lamin_api_client.ApiException
import ai.lamin.lamin_api_client.model.*
import ai.lamin.lamin_api_client.api.AccountsApi
import ai.lamin.lamin_api_client.api.InstanceArtifactsApi
import ai.lamin.lamin_api_client.api.InstanceRecordsApi
import ai.lamin.lamin_api_client.api.InstanceSchemaApi
import ai.lamin.lamin_api_client.api.InstanceStatisticsApi
import ai.lamin.lamin_api_client.api.InstanceTransformsApi

import ai.lamin.nf_lamin.hub.LaminHub
import ai.lamin.nf_lamin.hub.InstanceSettings

import nextflow.file.FileHelper

import java.nio.file.Path
import java.util.concurrent.ThreadLocalRandom

/**
 * Represents a Lamin instance.
 * This class is responsible for interacting with the Lamin API.
 *
 * @param hub The LaminHub instance.
 * @param owner The owner of the instance.
 * @param name The name of the instance.
 * @throws IllegalStateException if any of the parameters are null or invalid.
 */
@Slf4j(category = 'nextflow.lamin.instance.Instance')
@CompileStatic
class Instance {

    final protected LaminHub hub
    final protected InstanceSettings settings
    final protected ApiClient apiClient
    final protected AccountsApi accountsApi
    final protected InstanceArtifactsApi artifactsApi
    final protected InstanceRecordsApi recordsApi
    final protected InstanceSchemaApi schemaApi
    final protected InstanceStatisticsApi statisticsApi
    final protected InstanceTransformsApi transformsApi
    final protected Integer maxRetries
    final protected Integer retryDelay
    final protected Integer maxRetryDelay

    /**
     * Constructor for the Instance class.
     *
     * @param hub The LaminHub instance.
     * @param settings The settings for the instance.
     * @throws IllegalStateException if any of the parameters are null or invalid.
     */
    Instance(
        LaminHub hub,
        InstanceSettings settings,
        Integer maxRetries,
        Integer retryDelay,
        Integer maxRetryDelay
    ) {
        if (!hub) { throw new IllegalStateException('LaminHub is null. Please check the LaminHub instance.') }
        if (!settings) { throw new IllegalStateException('InstanceSettings is null. Please check the InstanceSettings instance.') }

        this.hub = hub
        this.settings = settings

        // Initialize the API client with the provided API URL
        // Note: We create a new ApiClient per Instance to support thread safety
        // as recommended by the lamin-api-client documentation
        this.apiClient = new ApiClient()
        this.apiClient.setBasePath(this.settings.apiUrl)

        // increase the timeout for the API client to 30 seconds
        this.apiClient.setReadTimeout(30000)
        this.apiClient.setConnectTimeout(30000)
        this.apiClient.setWriteTimeout(30000)

        // Authenticate via the LaminAccessToken bearer scheme. The supplier is invoked
        // per request, so hub-side token refreshes are picked up automatically. A null
        // token omits the Authorization header, which the instance API treats as
        // anonymous access (public reads); the publishable anon key is rejected here.
        this.apiClient.setBearerToken({
            this.hub.isAnonymous() ? null : this.hub.getAccessToken()
        } as java.util.function.Supplier<String>)

        // Initialize the specialized API instances
        this.accountsApi = new AccountsApi(this.apiClient)
        this.artifactsApi = new InstanceArtifactsApi(this.apiClient)
        this.recordsApi = new InstanceRecordsApi(this.apiClient)
        this.schemaApi = new InstanceSchemaApi(this.apiClient)
        this.statisticsApi = new InstanceStatisticsApi(this.apiClient)
        this.transformsApi = new InstanceTransformsApi(this.apiClient)

        // set maxRetries, retryDelay and maxRetryDelay
        this.maxRetries     = maxRetries
        this.retryDelay     = retryDelay
        this.maxRetryDelay  = maxRetryDelay
    }

    /**
     * The owner of the instance.
     * @return the owner
     */
    String getOwner() {
        return this.settings.owner
    }

    /**
     * The name of the instance.
     * @return the name
     */
    String getName() {
        return this.settings.name
    }

    /**
     * Get the LaminHub instance.
     * @return the hub
     */
    LaminHub getHub() {
        return this.hub
    }

    /**
     * Get the instance settings.
     * @return the settings
     */
    InstanceSettings getSettings() {
        return this.settings
    }

    /**
     * Get the maximum number of retries.
     * @return the max retries
     */
    Integer getMaxRetries() {
        return this.maxRetries
    }

    /**
     * Get the retry delay.
     * @return the retry delay
     */
    Integer getRetryDelay() {
        return this.retryDelay
    }

    /**
     * Get the API client.
     * @return the API client
     */
    ApiClient getApiClient() {
        return this.apiClient
    }

    /**
     * Fetch the instance statistics from the Lamin API.
     * @return the instance statistics
     * @throws ApiException if an error occurs while fetching the statistics
     */
    StatisticsResponse getInstanceStatistics() throws ApiException {
        return callApi("GET getInstanceStatistics") {
            this.statisticsApi.getInstanceStatisticsInstancesInstanceIdStatisticsGet(
                this.settings.id,
                [],
                null
            )
        }
    }

    /**
     * Get the non-empty tables from the Lamin API.
     * @return a Map of module name to the list of non-empty table names
     * @throws ApiException if an error occurs while fetching the non-empty tables
     */
    Map<String, List<String>> getNonEmptyTables() throws ApiException {
        NonEmptyTablesResponse response = callApi("GET getNonEmptyTables") {
            this.statisticsApi.getNonEmptyTablesInstancesInstanceIdNonEmptyTablesGet(
                this.settings.id,
                null
            )
        }

        return response?.getNonEmptyTables()
    }

    /**
     * Fetch the full instance schema from the Lamin API.
     * Returns the schema for all modules/models in the instance, including
     * field definitions, foreign keys, and many-to-many relationships.
     * @return a Map containing the instance schema
     * @throws ApiException if an error occurs while fetching the schema
     */
    Map getSchema() throws ApiException {
        Map response = callApi("GET getSchema") {
            this.schemaApi.getSchemaInstancesInstanceIdSchemaGet(
                this.settings.id,
                null
            )
        } as Map
        return response
    }

    /**
     * Get a record from the Lamin API
     * @param args A map containing the following keys:
     *    - moduleName: The name of the module (required)
     *    - modelName: The name of the model (required)
     *    - idOrUid: The ID or UID of the record (required)
     *    - limitToMany: The limit for many records (optional, default: 10)
     *    - includeForeignKeys: Whether to include foreign keys in the response (optional, default: false)
     *    - select: A list of fields to select (optional)
     * @return a map containing the record data
     * @throws IllegalStateException if any of the required arguments are null
     * @throws ApiException if an error occurs while fetching the record
     */
    Map getRecord(Map args) throws ApiException {
        // required args
        String moduleName = args.moduleName as String
        String modelName = args.modelName as String
        String idOrUid = args.idOrUid as String

        if (!moduleName) { throw new IllegalStateException('Module name is null. Please check the module name.') }
        if (!modelName) { throw new IllegalStateException('Model name is null. Please check the model name.') }
        if (!idOrUid) { throw new IllegalStateException('ID or UID is null. Please check the ID or UID.') }

        // Optional arguments
        Integer limitToMany = args.get('limitToMany', 10) as Integer
        Boolean includeForeignKeys = args.get('includeForeignKeys', false) as Boolean
        List<String> select = args.get('select', null) as List<String>

        // Create the request body
        GetRecordRequestBody body = new GetRecordRequestBody(
            select: select
        )

        // Do call
        Map response = callApi("POST getRecord", "${moduleName}.${modelName}, idOrUid=${idOrUid}") {
            this.recordsApi.getRecordInstancesInstanceIdModulesModuleNameModelNameIdOrUidPost(
                moduleName,
                modelName,
                idOrUid,
                this.settings.id,
                limitToMany,
                includeForeignKeys,
                null,
                body
            ) as Map
        }
        return response
    }

    /**
     * Get records from the Lamin API
     * @param args A map containing the following keys:
     *    - moduleName: The name of the module (required)
     *    - modelName: The name of the model (required)
     *    - limit: The limit for the number of records (optional, default: 50)
     *    - offset: The offset for pagination (optional, default: 0)
     *    - limitToMany: The limit for many records (optional, default: 10)
     *    - includeForeignKeys: Whether to include foreign keys in the response (optional, default: false)
     *    - search: The search term (optional)
     *    - orderBy: The order by clause (optional)
     *    - filter: The filter clause (optional)
     *    - select: A list of fields to select (optional)
     * @return a list of maps containing the record data
     * @throws IllegalStateException if any of the required arguments are null
     * @throws ApiException if an error occurs while fetching the records
     */
    List<Map> getRecords(
        Map args
    ) throws ApiException {
        // required args
        String moduleName = args.moduleName as String
        String modelName = args.modelName as String
        if (!moduleName) { throw new IllegalStateException('Module name is null. Please check the module name.') }
        if (!modelName) { throw new IllegalStateException('Model name is null. Please check the model name.') }

        // Optional arguments
        Integer limit = args.get('limit', 50) as Integer
        Integer offset = args.get('offset', 0) as Integer
        Integer limitToMany = args.get('limitToMany', 10) as Integer
        Boolean includeForeignKeys = args.get('includeForeignKeys', false) as Boolean
        String search = args.get('search', null) as String
        List<OrderByColumn> orderBy = args.get('orderBy', null) as List<OrderByColumn>
        Map<String, Object> filter = args.get('filter', null) as Map<String, Object>
        List<String> select = args.get('select', null) as List<String>

        // Create the request body
        GetRecordsRequestBody body = new GetRecordsRequestBody(
            select: select,
            filter: filter,
            orderBy: orderBy,
            search: search
        )

        // Do call
        List<Map> response = callApi("POST getRecords", "${moduleName}.${modelName}, filter=${filter}, limit=${limit}, offset=${offset}") {
            this.recordsApi.getRecordsInstancesInstanceIdModulesModuleNameModelNamePost(
                moduleName,
                modelName,
                this.settings.id,
                limit,
                offset,
                limitToMany,
                includeForeignKeys,
                null,
                body
            ) as List<Map>
        }
        return response
    }

    /**
     * Create a record in the Lamin API
     * @param args A map containing the following keys:
     *    - moduleName: The name of the module (required)
     *    - modelName: The name of the model (required)
     *    - data: The data to create the record (required)
     * @return a map containing the created record data
     * @throws IllegalStateException if any of the required arguments are null
     * @throws ApiException if an error occurs while creating the record
     */
    Map createRecord(Map args) {
        // required args
        String moduleName = args.moduleName as String
        String modelName = args.modelName as String
        if (!moduleName) { throw new IllegalStateException('Module name is null. Please check the module name.') }
        if (!modelName) { throw new IllegalStateException('Model name is null. Please check the model name.') }

        // Optional arguments
        // drop moduleName and modelName from body
        Map data = args.get('data', null) as Map

        // Do call
        List<Map> response = callApi("PUT createRecord", "${moduleName}.${modelName}, data=${data}") {
            this.recordsApi.createRecordsInstancesInstanceIdModulesModuleNameModelNamePut(
                moduleName,
                modelName,
                this.settings.id,
                data,
                null,
                null
            )
        } as List<Map>
        if (response == null || response.isEmpty()) {
            throw new IllegalStateException("Failed to create record. Response is empty.")
        }
        if (response.size() > 1) {
            log.warn "Multiple records created. Returning the first one."
        }
        return response[0]
    }

    /**
     * Update a record in the Lamin API
     * @param args A map containing the following keys:
     *    - moduleName: The name of the module (required)
     *    - modelName: The name of the model (required)
     *    - uid: The UID of the record (required)
     *    - data: The data to update the record (optional)
     * @return a map containing the updated record data
     * @throws IllegalStateException if any of the required arguments are null
     * @throws ApiException if an error occurs while updating the record
     */
    Map updateRecord(Map args) {
        // required args
        String moduleName = args.moduleName as String
        String modelName = args.modelName as String
        String uid = args.uid as String

        if (!moduleName) { throw new IllegalStateException('Module name is null. Please check the module name.') }
        if (!modelName) { throw new IllegalStateException('Model name is null. Please check the model name.') }
        if (!uid) { throw new IllegalStateException('UID is null. Please check the UID.') }

        // Optional arguments
        Map data = args.get('data', null) as Map

        // Do call
        Map response = callApi("PATCH updateRecord", "${moduleName}.${modelName}, uid=${uid}, data=${data}") {
            this.recordsApi.updateRecordInstancesInstanceIdModulesModuleNameModelNameUidPatch(
                moduleName,
                modelName,
                uid,
                this.settings.id,
                data,
                null
            ) as Map
        }
        return response
    }

    /**
     * Delete a record from the Lamin API
     * @param args A map containing the following keys:
     *    - moduleName: The name of the module (required)
     *    - modelName: The name of the model (required)
     *    - uid: The UID of the record (required)
     * @return true if the record was deleted successfully
     * @throws IllegalStateException if any of the required arguments are null
     * @throws ApiException if an error occurs while deleting the record
     */
    Boolean deleteRecord(Map args) {
        // required args
        String moduleName = args.moduleName as String
        String modelName = args.modelName as String
        String uid = args.uid as String

        if (!moduleName) { throw new IllegalStateException('Module name is null. Please check the module name.') }
        if (!modelName) { throw new IllegalStateException('Model name is null. Please check the model name.') }
        if (!uid) { throw new IllegalStateException('uid is null. Please check the uid.') }

        // Do call
        callApi("DELETE deleteRecord", "${moduleName}.${modelName}, uid=${uid}") {
            this.recordsApi.deleteRecordInstancesInstanceIdModulesModuleNameModelNameUidDelete(
                moduleName,
                modelName,
                uid,
                this.settings.id,
                null
            )
        }
        return true
    }

    /**
     * Upsert one or more records in the Lamin API.
     *
     * <p>Inserts new records or updates existing ones based on a conflict key. The
     * conflict columns must correspond to a unique constraint (or unique index) in the
     * database; otherwise the API returns a 422. This is the idempotent alternative to
     * {@link #createRecord} for link tables (e.g. {@code core.artifactproject}), avoiding
     * the need for a separate {@code getRecords} existence check.
     *
     * @param args A map containing the following keys:
     *    - moduleName: The name of the module (required)
     *    - modelName: The name of the model (required)
     *    - data: A single record (Map) or list of records (List&lt;Map&gt;) to upsert (required)
     *    - conflictColumns: List of column names forming the unique key (required)
     * @return a list of the full, upserted records as they exist in the database
     * @throws IllegalStateException if any of the required arguments are null
     * @throws ApiException if an error occurs while upserting the record(s)
     */
    List<Map> upsertRecord(Map args) {
        // required args
        String moduleName = args.moduleName as String
        String modelName = args.modelName as String
        Object data = args.get('data', null)
        List<String> conflictColumns = args.get('conflictColumns', null) as List<String>

        if (!moduleName) { throw new IllegalStateException('Module name is null. Please check the module name.') }
        if (!modelName) { throw new IllegalStateException('Model name is null. Please check the model name.') }
        if (data == null) { throw new IllegalStateException('Data is null. Please provide record data to upsert.') }
        if (!conflictColumns) { throw new IllegalStateException('conflictColumns is null or empty. Please provide the unique key column(s).') }

        // The generated Body serializer mishandles a bare Map (treats it as a JSON
        // primitive), so always send a list of records — the endpoint accepts both.
        List<Map> records = (data instanceof List) ? (data as List<Map>) : [data as Map]
        Body body = new Body(records)

        Object response = callApi("PUT upsertRecord", "${moduleName}.${modelName}, conflictColumns=${conflictColumns}, data=${data}") {
            this.recordsApi.upsertRecordsInstancesInstanceIdModulesModuleNameModelNameUpsertPut(
                moduleName,
                modelName,
                this.settings.id,
                conflictColumns,
                body,
                null
            )
        }
        // The endpoint returns a list of full records; normalise to List<Map>.
        if (response instanceof List) {
            return response as List<Map>
        }
        if (response instanceof Map) {
            return [response as Map]
        }
        return response == null ? [] : ([response] as List<Map>)
    }

    /**
     * Batch-update existing records in the Lamin API.
     *
     * <p>Updates rows matched by the {@code indexColumns} unique key. Unlike
     * {@link #upsertRecord}, this does NOT insert new rows — records that do not already
     * exist are not created.
     *
     * @param args A map containing the following keys:
     *    - moduleName: The name of the module (required)
     *    - modelName: The name of the model (required)
     *    - records: List of record Maps to update (required)
     *    - indexColumns: List of column names identifying each record (required)
     * @return a list of the updated records
     * @throws IllegalStateException if any of the required arguments are null
     * @throws ApiException if an error occurs while updating the records
     */
    List<Map> batchUpdateRecords(Map args) {
        // required args
        String moduleName = args.moduleName as String
        String modelName = args.modelName as String
        List<Map<String, Object>> records = args.get('records', null) as List<Map<String, Object>>
        List<String> indexColumns = args.get('indexColumns', null) as List<String>

        if (!moduleName) { throw new IllegalStateException('Module name is null. Please check the module name.') }
        if (!modelName) { throw new IllegalStateException('Model name is null. Please check the model name.') }
        if (!records) { throw new IllegalStateException('records is null or empty. Please provide records to update.') }
        if (!indexColumns) { throw new IllegalStateException('indexColumns is null or empty. Please provide the index column(s).') }

        BatchUpdateBody body = new BatchUpdateBody()
        body.setRecords(records)
        body.setIndexColumns(indexColumns)

        List<Map> response = callApi("PATCH batchUpdateRecords", "${moduleName}.${modelName}, indexColumns=${indexColumns}, n=${records.size()}") {
            this.recordsApi.batchUpdateRecordsInstancesInstanceIdModulesModuleNameModelNameBatchUpdatePatch(
                moduleName,
                modelName,
                this.settings.id,
                body,
                null
            ) as List<Map>
        }
        return response == null ? [] : response
    }

    /**
     * Batch-delete existing records in the Lamin API.
     *
     * <p>Deletes rows matched by the key(s) in each record. Each record is a Map
     * containing the column(s) identifying a row to delete (e.g. {@code [{"id":1}, {"id":2}]}
     * or a composite key like {@code [{"artifact_id":1,"project_id":2}]}).
     *
     * @param args A map containing the following keys:
     *    - moduleName: The name of the module (required)
     *    - modelName: The name of the model (required)
     *    - records: List of record Maps identifying rows to delete (required)
     * @return the number of records deleted
     * @throws IllegalStateException if any of the required arguments are null
     * @throws ApiException if an error occurs while deleting the records
     */
    Integer batchDeleteRecords(Map args) {
        // required args
        String moduleName = args.moduleName as String
        String modelName = args.modelName as String
        List<Map<String, Object>> records = args.get('records', null) as List<Map<String, Object>>

        if (!moduleName) { throw new IllegalStateException('Module name is null. Please check the module name.') }
        if (!modelName) { throw new IllegalStateException('Model name is null. Please check the model name.') }
        if (!records) { throw new IllegalStateException('records is null or empty. Please provide records to delete.') }

        BatchDeleteBody body = new BatchDeleteBody()
        body.setRecords(records)

        BatchDeleteResponse response = callApi("POST batchDeleteRecords", "${moduleName}.${modelName}, n=${records.size()}") {
            this.recordsApi.batchDeleteRecordsInstancesInstanceIdModulesModuleNameModelNameBatchDeletePost(
                moduleName,
                modelName,
                this.settings.id,
                body,
                null
            )
        }
        return response == null ? 0 : response.getDeletedCount()
    }

    /**
     * Fetch a transform by its UID from the Lamin API.
     * @param uid The UID of the transform (required)
     * @return a map containing the transform data, or null if not found
     * @throws IllegalStateException if the UID is null
     * @throws ApiException if an error occurs while fetching the transform
     */
    Map fetchTransform(String uid) {
        if (!uid) { throw new IllegalStateException('Transform UID is null. Please check the UID.') }

        return getRecord(
            moduleName: 'core',
            modelName: 'transform',
            idOrUid: uid,
            includeForeignKeys: true
        )
    }

    /**
     * Find transforms matching the given filter conditions.
     * @param filter A map of filter conditions in the API format,
     *    e.g. [and: [[key: [eq: 'my-transform']], [version: [eq: '1.0.0']]]]
     * @return a list of maps containing matching transform data (may be empty)
     * @throws ApiException if an error occurs while searching for transforms
     */
    List<Map> findTransforms(Map filter = [:]) {
        return getRecords(
            moduleName: 'core',
            modelName: 'transform',
            filter: filter,
            includeForeignKeys: true
        )
    }

    /**
     * Fetch a run by its UID from the Lamin API.
     * @param uid The UID of the run (required)
     * @return a map containing the run data, or null if not found
     * @throws IllegalStateException if the UID is null
     * @throws ApiException if an error occurs while fetching the run
     */
    Map fetchRun(String uid) {
        if (!uid) { throw new IllegalStateException('Run UID is null. Please check the UID.') }

        return getRecord(
            moduleName: 'core',
            modelName: 'run',
            idOrUid: uid,
            includeForeignKeys: true
        )
    }

    /**
     * Find runs matching the given filter conditions.
     * @param filter A map of filter conditions in the API format,
     *    e.g. [and: [[transform_id: [eq: 123]], [status: [eq: 0]]]]
     * @return a list of maps containing matching run data (may be empty)
     * @throws ApiException if an error occurs while searching for runs
     */
    List<Map> findRuns(Map filter = [:]) {
        return getRecords(
            moduleName: 'core',
            modelName: 'run',
            filter: filter,
            includeForeignKeys: true
        )
    }

    /**
     * Create a run in the Lamin API.
     * @param data A map containing the run data (e.g., transform_id, started_at, status).
     *    Required fields:
     *    - transform_id: The ID of the associated transform (int)
     *    Recommended fields:
     *    - created_at: The creation time (ISO string with microseconds + timezone, e.g. "2026-02-20T10:30:00.000000+00:00")
     *    - started_at: The start time (same format as created_at)
     *    - _status_code: The run status code (int, e.g. RunStatus.STARTED.code)
     *    Optional fields:
     *    - name: Run name (String — must be a plain String, not a GString)
     *    - reference: External reference such as a Seqera Platform watch URL (String, max 255 chars)
     *    - reference_type: Type of the reference, e.g. "Seqera" (String, max 25 chars)
     *    - space_id: Space ID (int)
     *    - branch_id: Branch ID (int)
     *
     *    IMPORTANT: All values must be plain types. Groovy GStrings, java.util.Date
     *    objects, and non-int numeric types will be rejected. See the API Pitfalls
     *    section in AGENTS.md for details.
     *
     * @return a map containing the created run data
     * @throws IllegalStateException if data is null or contains invalid types
     * @throws ApiException if an error occurs while creating the run
     */
    Map createRun(Map data) {
        if (!data) { throw new IllegalStateException('Run data is null. Please provide run data.') }

        // Validate date fields are Strings (not Date objects)
        for (String dateField : ['created_at', 'started_at', 'finished_at']) {
            Object val = data.get(dateField)
            if (val != null && !(val instanceof String)) {
                throw new IllegalArgumentException(
                    "createRun field '${dateField}' must be an ISO 8601 String with microsecond precision " +
                    "(e.g. '2026-02-20T10:30:00.000000+00:00'), got ${val.getClass().simpleName}. " +
                    "Use OffsetDateTime.now().format(DateTimeFormatter.ofPattern(\"yyyy-MM-dd'T'HH:mm:ss.SSSSSSxxx\")) to format."
                )
            }
        }

        // Validate numeric fields are int
        for (String intField : ['_status_code', 'transform_id', 'space_id', 'branch_id', 'created_on_id']) {
            Object val = data.get(intField)
            if (val != null && !(val instanceof Integer)) {
                throw new IllegalArgumentException(
                    "createRun field '${intField}' must be an int, got ${val.getClass().simpleName}. " +
                    "Cast with (int) value or (value as Number).intValue()."
                )
            }
        }

        return createRecord(
            moduleName: 'core',
            modelName: 'run',
            data: data
        )
    }

    /**
     * Find a record by name (lookup only, no creation).
     *
     * Searches for a record with an exact name match in the given module/model.
     *
     * @param moduleName The module name (e.g., 'core')
     * @param modelName The model name (e.g., 'project', 'ulabel', 'space')
     * @param name The name to search for
     * @return the found record map, or null if no record exists with the given name
     * @throws IllegalStateException if moduleName, modelName, or name is null
     * @throws ApiException if an error occurs while querying
     */
    Map findByName(String moduleName, String modelName, String name) {
        if (!moduleName) { throw new IllegalStateException('Module name is null.') }
        if (!modelName) { throw new IllegalStateException('Model name is null.') }
        if (!name) { throw new IllegalStateException('Name is null.') }

        log.trace "findByName: ${moduleName}.${modelName}, name='${name}'"

        List<Map> existing = getRecords(
            moduleName: moduleName,
            modelName: modelName,
            filter: [name: [eq: name]]
        )
        if (existing) {
            log.trace "Found existing ${moduleName}.${modelName} with name='${name}': uid=${existing[0].uid}"
            return existing[0]
        }

        log.trace "No ${moduleName}.${modelName} found with name='${name}'"
        return null
    }

    /**
     * Find a record by name, or create it if it doesn't exist.
     *
     * Searches for a record with an exact name match. If no record is found,
     * creates a new one with the provided name (and optional extra fields).
     * Useful for resolving user-friendly names (e.g., project names, ulabel names) to records.
     *
     * @param moduleName The module name (e.g., 'core')
     * @param modelName The model name (e.g., 'project', 'ulabel', 'space')
     * @param name The name to search for or create with
     * @param extraData Optional additional fields to include when creating a new record
     *                  (e.g., [branch_id: 42]). Ignored when an existing record is found.
     * @return the found or newly created record map
     * @throws IllegalStateException if moduleName, modelName, or name is null
     * @throws ApiException if an error occurs while querying or creating the record
     */
    Map findOrCreateByName(String moduleName, String modelName, String name, Map<String, Object> extraData = null) {
        if (!moduleName) { throw new IllegalStateException('Module name is null.') }
        if (!modelName) { throw new IllegalStateException('Model name is null.') }
        if (!name) { throw new IllegalStateException('Name is null.') }

        log.trace "findOrCreateByName: ${moduleName}.${modelName}, name='${name}'"

        List<Map> existing = getRecords(
            moduleName: moduleName,
            modelName: modelName,
            filter: [name: [eq: name]]
        )
        if (existing) {
            log.trace "Found existing ${moduleName}.${modelName} with name='${name}': uid=${existing[0].uid}"
            return existing[0]
        }

        log.trace "No ${moduleName}.${modelName} found with name='${name}', creating new record"
        Map<String, Object> data = [name: name] as Map<String, Object>
        if (extraData) {
            data.putAll(extraData)
        }
        Map created = createRecord(
            moduleName: moduleName,
            modelName: modelName,
            data: data
        )
        log.trace "Created new ${moduleName}.${modelName} with name='${name}': uid=${created.uid}"
        return created
    }

    /**
     * Get the account information from the Lamin API.
     * @return the caller's account
     * @throws ApiException if an error occurs while fetching the account information
     */
    Account getAccount() {
        return callApi("GET getAccount") {
            this.accountsApi.getCallerAccountAccountGet()
        }
    }

    /**
     * Create a transform in the Lamin API.
     * @param args A map containing the following
     *    - key: The key for the transform (required)
     *    - kind: The kind of the transform (required)
     *    - source_code: The source code for the transform (required)
     *    - version_tag: The version_tag of the transform (optional)
     *    - reference: The reference for the transform (optional)
     *    - reference_type: The reference type for the transform (optional)
     *    - description: The description of the transform (optional)
     * @return a map containing the created transform data
     * @throws IllegalStateException if any of the required arguments are null
     * @throws ApiException if an error occurs while creating the transform
    */
    Map createTransform(Map args) {
        // Required args
        String key = args.key as String
        String kind = args.kind as String
        String sourceCode = args.source_code as String

        if (!key) { throw new IllegalStateException('Key is null. Please check the key.') }
        if (!kind) { throw new IllegalStateException('Kind is null. Please check the kind.') }
        if (!sourceCode) { throw new IllegalStateException('Source code is null. Please check the source code.') }

        // create the request body
        CreateTransformRequestBody body = new CreateTransformRequestBody(
            key: key,
            kind: kind,
            sourceCode: sourceCode
        );

        // Optional args
        for (field in ["version_tag", "reference", "reference_type", "description"]) {
            if (args.containsKey(field)) {
                body.putKwargsItem(field, args[field])
            }
        }

        // Do call
        Map response = callApi("POST createTransform", "${body.toJson()}") {
            this.transformsApi.createTransformInstancesInstanceIdTransformsPost(
                this.settings.id,
                body,
                null
            ) as Map
        }

        Map responseBody = response?.body as Map

        if (responseBody?.transform == null) {
            throw new IllegalStateException("Failed to create transform. Response: ${response}")
        }

        return responseBody?.transform as Map
    }

    /**
     * Create an artifact in the Lamin API.
     * @param args A map containing the following keys:
     *    - path: The path to the artifact (required)
     *    - Any other fields will be passed as kwargs to the API
     * @return a map containing the created artifact data
     * @throws IllegalStateException if the path is null or empty
     * @throws ApiException if an error occurs while creating the artifact
     */
    Map createArtifact(Map<String, Object> args) {
        // Required args
        String path = args.path as String
        if (!path) { throw new IllegalStateException('Path is null or empty. Please check the path.') }

        // Create body
        CreateArtifactRequestBody body = new CreateArtifactRequestBody(
            path: path
        )

        // Pass all other args as kwargs (excluding 'path')
        // Cast GString values to String to avoid Jackson serialization issues
        args.each { String key, Object value ->
            if (key != 'path') {
                body.putKwargsItem(key, value instanceof GString ? value.toString() : value)
            }
        }

        // Do call
        Map<String, Object> response = callApi("POST createArtifact", "${body.toJson()}") {
            this.artifactsApi.createArtifactInstancesInstanceIdArtifactsCreatePost(
                this.settings.id,
                body,
                null
            ) as Map<String, Object>
        }

        // callApi returns null for a 404, after logging the response at debug level
        if (response == null) {
            throw new IllegalStateException('The hub answered 404 Not Found, its response is in .nextflow.log')
        }

        Map<String, Object> responseBody = response.body as Map<String, Object>
        if (!responseBody?.artifact) {
            throw new IllegalStateException("Failed to create artifact. Response: ${response}")
        }

        return responseBody?.artifact as Map<String, Object>
    }

    /**
     * Get an artifact by its storage path.
     * @param path The storage path of the artifact (required)
     * @return a map containing the artifact data, or null if not found or path is invalid
     * @throws IllegalStateException if the path is null or empty
     * @throws ApiException if an unexpected error occurs while fetching the artifact
     */
    Map getArtifactByPath(String path) {
        if (!path) { throw new IllegalStateException('Path is null or empty. Please check the path.') }

        Map<String, Object> response = callApi("GET getArtifactByPath", "path=${path}") {
            try {
                // Inner try-catch is a workaround for older API versions returning 500 instead of 404
                // when artifact doesn't exist. Newer API versions return 404 directly (handled by callApi).
                // This workaround prevents retries on DoesNotExist errors from legacy API.
                // See: https://github.com/laminlabs/laminhub-public/issues/196
                this.artifactsApi.getArtifactByPathInstancesInstanceIdArtifactsByPathGet(
                    this.settings.id,
                    path,
                    null
                ) as Map<String, Object>
            } catch (ApiException innerEx) {
                // Handle 500 with DoesNotExist inside closure to prevent retries (legacy API behavior)
                if (innerEx.getCode() == 500 && innerEx.getResponseBody()?.contains('DoesNotExist')) {
                    log.trace "Artifact not found at path (500 DoesNotExist, legacy API): ${path}"
                    return null
                }
                throw innerEx
            }
        }

        // If response is null (from DoesNotExist handling above or 404 from callApi), return null
        if (response == null) {
            return null
        }

        // Successful response - extract artifact from body
        Map<String, Object> body = response?.body as Map<String, Object>
        if (body?.artifact) {
            return body?.artifact as Map<String, Object>
        }

        // Unexpected response format
        log.warn "Unexpected response format from getArtifactByPath: ${response}"
        return null
    }

    /**
     * Upload an artifact to the Lamin API.
     * @param args A map containing the following keys:
     *    - file: The file to upload (required)
     *    - Any other fields will be passed as kwargs to the API
     * @return a map containing the uploaded artifact data
     * @throws IllegalStateException if the file is null or does not exist
     * @throws ApiException if an error occurs while uploading the artifact
     */
    Map uploadArtifact(Map<String, Object> args) {
        // Required args
        File file = args.file as File
        if (!file || !file.exists()) {
            throw new IllegalStateException('File is null or does not exist. Please check the file.')
        }

        // Create kwargs from all args (excluding 'file')
        // Cast GString values to String to avoid Jackson serialization issues
        Map<String, Object> kwargs = [:]
        args.each { String key, Object value ->
            if (key != 'file') {
                kwargs[key] = value instanceof GString ? value.toString() : value
            }
        }
        String kwargsString = kwargs ? groovy.json.JsonOutput.toJson(kwargs) : '{}'

        // Do call
        Map<String, Object> response = callApi("POST uploadArtifact", "file=${file}, kwargs=${kwargsString}") {
            this.artifactsApi.uploadArtifactInstancesInstanceIdArtifactsUploadPost(
                this.settings.id,
                file,
                null,
                kwargsString
            ) as Map<String, Object>
        }

        Map<String, Object> responseBody = response?.body as Map<String, Object>
        if (!responseBody?.artifact) {
            throw new IllegalStateException("Failed to upload artifact. Response: ${response}")
        }
        return responseBody?.artifact as Map<String, Object>
    }

    /**
     * Retrieves the storage path for an artifact from LaminDB by its UID.
     *
     * This method queries the LaminDB instance to find an artifact matching the given UID
     * (using a startswith match to support both base UIDs and versioned UIDs), retrieves
     * its storage information, and constructs the full storage path.
     *
     * If multiple artifacts match (e.g., multiple versions), the most recently updated
     * artifact is selected.
     *
     * @param uid The artifact UID (must be 16 or 20 characters long)
     * @return A Path object representing the storage location (e.g., s3://bucket/path, gs://bucket/path)
     * @throws IllegalStateException if the UID is null, empty, or has invalid length
     * @throws ApiException if no artifact is found or if the API call fails
     */
    Path getArtifactFromUid(String uid) throws ApiException {
        Map<String, Object> info = getArtifactStorageInfo(uid)
        String storageRoot = info.storageRoot as String
        String artifactKey = info.artifactKey as String

        // resolve full path using FileHelper to properly handle cloud URIs (s3://, gs://, etc.)
        Path storagePath = FileHelper.asPath(storageRoot)
        Path artifactPath = storagePath.resolve(artifactKey)
        log.debug "Artifact ${uid} resolved to path: '${artifactPath.toUri()}'"

        return artifactPath
    }

    /**
     * Retrieves the storage information for an artifact from LaminDB by its UID.
     *
     * This method queries the LaminDB instance to find an artifact matching the given UID
     * (using a startswith match to support both base UIDs and versioned UIDs), retrieves
     * its storage information, and returns the storage root and artifact key separately.
     *
     * If multiple artifacts match (e.g., multiple versions), the most recently updated
     * artifact is selected.
     *
     * @param uid The artifact UID (must be 16 or 20 characters long)
     * @return A Map containing 'storageRoot' (e.g., "s3://bucket") and 'artifactKey' (e.g., ".lamindb/uid.txt")
     * @throws IllegalStateException if the UID is null, empty, or has invalid length
     * @throws ApiException if no artifact is found or if the API call fails
     */
    Map<String, Object> getArtifactStorageInfo(String uid) throws ApiException {

        if (!uid) {
            throw new IllegalStateException('UID is null or empty. Please check the UID.')
        }
        if (uid.length() != 16 && uid.length() != 20) {
            throw new IllegalStateException("UID '${uid}' is not valid. It should be 16 or 20 characters long.")
        }

        // look up artifact by uid
        Map args = [
            moduleName: 'core',
            modelName: 'artifact',
            limit: 1,
            offset: 0,
            includeForeignKeys: true,
            orderBy: [['field': 'updated_at', 'descending': true]],
            filter: [
                'uid': ['startswith': uid]
            ]
        ]
        List<Map> records = getRecords(args)

        if (records.size() == 0) {
            throw new ApiException("No artifact found with uid starting with '${uid}'")
        }
        Map artifact = records[0]
        log.debug "Found ${records.size()} artifact(s) with uid starting with '${uid}', using ${artifact.uid}"

        // get storage info
        Map storage = getStorage(artifact.storage_id as Integer)
        String storageRoot = storage.root as String

        // get artifact key
        String artifactKey = autoStorageKeyFromArtifact(artifact)
        // the key comes from the instance and is resolved onto the storage root, so it must stay inside it
        if (artifactKey.startsWith('/') || artifactKey.split('/').any { String s -> s in ['.', '..'] }) {
            throw new ApiException("Artifact ${artifact.uid} has an unsafe storage key: '${artifactKey}'")
        }

        return [
            storageRoot: storageRoot,
            artifactKey: artifactKey,
            artifactUid: artifact.uid as String
        ]
    }

    // ------------------- PRIVATE METHODS -------------------
    /**
     * Call the Lamin API with the provided closure.
     * This method handles token expiration and refreshes the token if necessary.
     * Traces the operation before and after the call, and warns on retries.
     *
     * Error handling follows the LaminDB API error mapping:
     * - 401: Token expired - refresh and retry once
     * - 404: Not found (DoesNotExist, UnknownStorageLocation, BlobHashNotFound) - return null
     * - 400: Bad request (ValidationError, InvalidArgument, etc.) - throw immediately
     * - 403: Forbidden (NoWriteAccess) - throw immediately
     * - 409: Conflict (MultipleResultsFound, UpdateContext, IntegrityError) - throw immediately
     * - 5xx: Server errors - retry up to maxRetries with exponential backoff and jitter
     *
     * @param opName  The name of the API operation, e.g. "POST createArtifact"
     * @param opArgs  Optional string describing the key arguments, e.g. "path=s3://bucket/key"
     * @param closure The closure performing the API call (auth is applied by the client's
     *                bearer-token supplier, see the constructor)
     * @return the result of the closure call
     * @throws ApiException if an error occurs while calling the API
     */
    protected <T> T callApi(String opName, String opArgs = null, Closure<T> closure) throws ApiException {
        String callId = UUID.randomUUID().toString().substring(0, 8)
        String fullDesc = opArgs ? "[${callId}] ${opName}: ${opArgs}" : "[${callId}] ${opName}"
        Integer retries = 0
        boolean tokenRefreshed = false
        while (true) {
            log.trace fullDesc
            try {
                T result = closure.call()
                log.trace "[${callId}] response: ${result}"
                return result
            } catch (ApiException e) {
                String errorDesc = "[${callId}] ${opName} - status ${e.code}"
                if (e.code == 401 && !tokenRefreshed) {
                    // Token expired, refresh it and retry once via the loop
                    log.debug "${errorDesc} - Refreshing token and retrying... Response: ${e.responseBody}"
                    this.hub.refreshAccessToken()
                    tokenRefreshed = true
                } else if (e.code == 401) {
                    // Already refreshed once; give up
                    log.debug "${errorDesc} - Not retrying (token already refreshed). Response: ${e.responseBody}"
                    throw e
                } else if (e.code == 404) {
                    // Not found (DoesNotExist, UnknownStorageLocation, BlobHashNotFound)
                    // Do not retry; resource does not exist
                    log.debug "${errorDesc} - Not retrying. Response: ${e.responseBody}"
                    return null
                } else if (e.code == 400) {
                    // Bad request (ValidationError, InvalidArgument, NotebookNotSaved, MissingContextUID, FieldValidationError)
                    // Do not retry; the request itself is invalid
                    log.debug "${errorDesc} - Not retrying. Response: ${e.responseBody}"
                    throw e
                } else if (e.code == 403) {
                    // Forbidden: the user lacks permission for whatever was attempted
                    // (NoWriteAccess, or a storage location not accessible via Lamin Hub,
                    // etc.). Don't retry; surface an actionable message naming the user,
                    // the operation and its data (the handle is filled in by the caller).
                    log.debug "${errorDesc} - Not retrying (permission denied). Response: ${e.responseBody}"
                    throw new PermissionDeniedException(opName, opArgs, e)
                } else if (e.code == 409) {
                    // Conflict (MultipleResultsFound, UpdateContext, IntegrityError)
                    // Do not retry; data conflict won't resolve with retry
                    log.debug "${errorDesc} - Not retrying. Response: ${e.responseBody}"
                    throw e
                } else if (e.code >= 500 && isPermanentServerError(e)) {
                    // Permanent server error (e.g. UnknownStorageLocation, BlobHashNotFound)
                    // Do not retry; the error indicates a permanent condition, not a transient failure
                    log.debug "${errorDesc} - Not retrying (permanent server error). Response: ${e.responseBody}"
                    throw e
                } else if (e.code >= 500 && isLegacyPermissionError(e)) {
                    // Transitional: before laminhub#5363 maps permission failures to a 403,
                    // they surface as a 5xx whose body names the underlying error (e.g.
                    // "PermissionError: Forbidden" or "FileNotFoundError: s3://..."). Treat
                    // those the same as a 403 so the user still gets an actionable message.
                    // Remove once the API reliably returns 403 for this case.
                    log.debug "${errorDesc} - Not retrying (permission denied). Response: ${e.responseBody}"
                    throw new PermissionDeniedException(opName, opArgs, e)
                } else if (retries < this.maxRetries) {
                    // Retry for 5xx server errors and other unexpected errors.
                    // Use exponential backoff with full jitter so that a burst of
                    // concurrent workers hitting the same 502 don't all retry in
                    // lockstep and re-saturate the backend.
                    long backoff = computeBackoffMillis(retries)
                    log.debug "${errorDesc} - Retrying (${retries + 1}/${this.maxRetries}) in ${backoff}ms... Response: ${e.responseBody}"
                    Thread.sleep(backoff)
                    retries++
                } else {
                    throw e
                }
            }
        }
    }

    /**
     * Compute the backoff sleep before the next retry, using exponential backoff
     * with full jitter: a random duration in [0, min(retryDelay * 2^retries, cap)].
     *
     * Exponential growth spreads successive retries further apart; the jitter
     * decorrelates concurrent workers so they don't retry in lockstep and
     * re-saturate the backend. The exponent is clamped to avoid overflow when
     * retryDelay/maxRetries are configured to large values.
     *
     * @param retries the number of retries already attempted (0 for the first retry)
     * @return the backoff duration in milliseconds
     */
    protected long computeBackoffMillis(int retries) {
        int shift = Math.min(retries, 30)
        long exponential = (long) this.retryDelay << shift
        long capped = Math.min(exponential, (long) this.maxRetryDelay)
        // full jitter: random in [0, capped]
        return ThreadLocalRandom.current().nextLong(capped + 1L)
    }

    /**
     * Returns true if a 5xx ApiException represents a permanent error that should not be retried.
     * Detects known error classes embedded in Lambda execution error messages.
     */
    protected static boolean isPermanentServerError(ApiException e) {
        String body = e.responseBody ?: ''
        return body.contains('UnknownStorageLocation') ||
               body.contains('BlobHashNotFound')
    }

    /**
     * Transitional: before laminhub#5363 maps permission failures to a 403, they
     * surface as a 5xx whose body names the underlying error. Detect those by body so
     * they can be treated like a 403. Observed current bodies include
     * "... -- PermissionError: Forbidden" and "... -- FileNotFoundError: s3://...".
     * Remove once the API reliably returns 403 for this case.
     */
    protected static boolean isLegacyPermissionError(ApiException e) {
        String body = e.responseBody ?: ''
        return body.contains('PermissionError') ||
               body.contains('AccessDenied') ||
               body.contains('Forbidden') ||
               body.contains('FileNotFoundError') ||
               body.toLowerCase().contains('permission denied')
    }

    protected Map getStorage(Integer id) throws ApiException {
        log.trace "GET getStorage: id=${id}"

        Map response = getRecord([
            moduleName: 'core',
            modelName: 'storage',
            idOrUid: id,
            includeForeignKeys: false
        ])
        log.trace "Response from getStorage: ${response}"
        return response
    }

    // Ported from https://github.com/laminlabs/lamindb/blob/2f6be06614a7e567fc8db3ebaa0b3c370368105f/lamindb/core/storage/paths.py#L27-L47
    private String autoStorageKeyFromArtifact(Map artifact) {
        if (artifact.containsKey('_real_key') && artifact._real_key != null) {
            return artifact._real_key as String
        }
        String key = artifact.key as String
        Boolean keyIsVirtual = artifact.containsKey('_key_is_virtual') ? artifact._key_is_virtual as Boolean : false
        String uid = artifact.uid as String
        String suffix = artifact.suffix as String
        Boolean overwriteVersions = artifact.containsKey('_overwrite_versions') ? artifact._overwrite_versions as Boolean : false
        if (key == null || keyIsVirtual) {
            return autoStorageKeyFromArtifactUid(
                uid, suffix, overwriteVersions
            )
        }
        return key
    }

    private static final String AUTO_KEY_PREFIX = '.lamindb/'

    private String autoStorageKeyFromArtifactUid(
        String uid, String suffix, Boolean overwriteVersions
    ) {
        assert suffix != null // Suffix cannot be null.
        String uidStorage
        if (overwriteVersions) {
            uidStorage = uid.substring(0, 16)  // 16 chars, leave 4 chars for versioning
        } else {
            uidStorage = uid
        }
        String storageKey = "${AUTO_KEY_PREFIX}${uidStorage}${suffix}"
        return storageKey
    }

}
