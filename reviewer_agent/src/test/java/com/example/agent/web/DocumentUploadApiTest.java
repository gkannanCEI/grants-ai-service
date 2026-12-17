package com.example.agent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.example.agent.document.DocumentRegistry;
import com.example.agent.document.IngestResult;
import com.example.agent.document.InMemoryDocumentStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * End-to-end check of the document-details feature through the real application:
 * real controller, ingestion (Tika + in-memory store), Flyway migrations V1..V4,
 * Hibernate schema validation and a real PostgreSQL in a throwaway container.
 * Milvus is off (agent.vector.enabled=false), so there is no vector store to touch.
 */
@Testcontainers
@SpringBootTest(properties = {
        "agent.vector.enabled=false",
        "agent.ingest.run-on-startup=false",
        "agent.provider.api-key=test-key-not-used",
        "agent.cors.allowed-origins="
})
@AutoConfigureMockMvc
class DocumentUploadApiTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16");

    /** Base folder for the ingest-directory test, created before the context starts. */
    static final Path SOURCE_DIR = createTempDir();

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("doc-details-test");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
        registry.add("agent.ingest.source-dir", SOURCE_DIR::toString);
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired InMemoryDocumentStore documentStore;
    @Autowired ObjectMapper mapper;
    @Autowired DocumentRegistry registry;
    @Autowired org.springframework.transaction.PlatformTransactionManager txManager;

    private static String newApp() {
        return "APP-" + UUID.randomUUID();
    }

    private static MockMultipartFile txt(String name) {
        return new MockMultipartFile("file", name, "text/plain",
                "Eligible applicants must be registered non-profits.".getBytes(StandardCharsets.UTF_8));
    }

    private int rowCount() {
        return jdbc.queryForObject("SELECT count(*) FROM indexed_document", Integer.class);
    }

    private Map<String, Object> row(String documentId) {
        return jdbc.queryForMap("SELECT document_type, title, description, opt_extract_knowledge_objects, "
                + "opt_build_ontology, opt_generate_policy_objects FROM indexed_document WHERE document_id = ?",
                documentId);
    }

    // ── Upload with all fields ───────────────────────────────────────────────

    @Test
    void uploadWithAllFields_storesThem_andResponseAndListReturnThem() throws Exception {
        String app = newApp();

        MvcResult res = mvc.perform(multipart("/api/documents/upload").file(txt("Grant Policy.txt"))
                        .param("applicationId", app)
                        .param("documentType", "POLICY_MANUAL")
                        .param("title", "  Eligibility policy  ")
                        .param("description", "  Who may apply and when.  ")
                        .param("extractKnowledgeObjects", "false")
                        .param("buildOntology", "false")
                        .param("generateStructuredPolicyObjects", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applicationId").value(app))
                .andExpect(jsonPath("$.fileName").value("Grant Policy.txt"))
                .andExpect(jsonPath("$.documentType").value("POLICY_MANUAL"))
                .andExpect(jsonPath("$.title").value("Eligibility policy"))
                .andExpect(jsonPath("$.description").value("Who may apply and when."))
                .andExpect(jsonPath("$.extractKnowledgeObjects").value(false))
                .andExpect(jsonPath("$.buildOntology").value(false))
                .andExpect(jsonPath("$.generateStructuredPolicyObjects").value(false))
                .andReturn();

        String documentId = mapper.readTree(res.getResponse().getContentAsString()).get("documentId").asText();

        // stored in the database row
        Map<String, Object> row = row(documentId);
        assertThat(row.get("document_type")).isEqualTo("POLICY_MANUAL");
        assertThat(row.get("title")).isEqualTo("Eligibility policy");
        assertThat(row.get("description")).isEqualTo("Who may apply and when.");
        assertThat(row.get("opt_extract_knowledge_objects")).isEqualTo(false);
        assertThat(row.get("opt_build_ontology")).isEqualTo(false);
        assertThat(row.get("opt_generate_policy_objects")).isEqualTo(false);

        // and returned by the list endpoint
        mvc.perform(get("/api/documents/{app}", app))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].documentId").value(documentId))
                .andExpect(jsonPath("$[0].status").value("INDEXED"))
                .andExpect(jsonPath("$[0].documentType").value("POLICY_MANUAL"))
                .andExpect(jsonPath("$[0].title").value("Eligibility policy"))
                .andExpect(jsonPath("$[0].description").value("Who may apply and when."))
                .andExpect(jsonPath("$[0].extractKnowledgeObjects").value(false))
                .andExpect(jsonPath("$[0].buildOntology").value(false))
                .andExpect(jsonPath("$[0].generateStructuredPolicyObjects").value(false));

        // the global list returns them too
        MvcResult all = mvc.perform(get("/api/documents")).andExpect(status().isOk()).andReturn();
        boolean found = false;
        for (JsonNode n : mapper.readTree(all.getResponse().getContentAsString())) {
            if (documentId.equals(n.get("documentId").asText())) {
                found = true;
                assertThat(n.get("documentType").asText()).isEqualTo("POLICY_MANUAL");
            }
        }
        assertThat(found).isTrue();
    }

    @Test
    void everyAllowedDocumentType_isStored() throws Exception {
        for (String type : List.of("BRD", "IMPLEMENTATION_PLAN", "POLICY_MANUAL", "REGULATION", "OTHER")) {
            String app = newApp();
            mvc.perform(multipart("/api/documents/upload").file(txt("a.txt"))
                            .param("applicationId", app).param("documentType", type))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.documentType").value(type));
            mvc.perform(get("/api/documents/{app}", app))
                    .andExpect(jsonPath("$[0].documentType").value(type));
        }
    }

    @Test
    void titleOf255AndDescriptionOf2000_areAcceptedAndStoredWhole() throws Exception {
        String app = newApp();
        String title = "t".repeat(255);
        String description = "d".repeat(2000);

        mvc.perform(multipart("/api/documents/upload").file(txt("a.txt"))
                        .param("applicationId", app).param("title", title).param("description", description))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value(title))
                .andExpect(jsonPath("$.description").value(description));
    }

    // ── Old behaviour: only the file ─────────────────────────────────────────

    @Test
    void uploadWithOnlyTheFile_keepsWorking_withDefaults() throws Exception {
        String app = newApp();

        MvcResult res = mvc.perform(multipart("/api/documents/upload").file(txt("Annual Report.v2.txt"))
                        .param("applicationId", app))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fileName").value("Annual Report.v2.txt"))
                .andExpect(jsonPath("$.documentType").value("OTHER"))
                .andExpect(jsonPath("$.title").value("Annual Report.v2"))   // file name without extension
                .andExpect(jsonPath("$.description").doesNotExist())
                .andExpect(jsonPath("$.extractKnowledgeObjects").value(true))
                .andExpect(jsonPath("$.buildOntology").value(true))
                .andExpect(jsonPath("$.generateStructuredPolicyObjects").value(true))
                .andReturn();

        String documentId = mapper.readTree(res.getResponse().getContentAsString()).get("documentId").asText();
        Map<String, Object> row = row(documentId);
        assertThat(row.get("document_type")).isEqualTo("OTHER");
        assertThat(row.get("title")).isEqualTo("Annual Report.v2");
        assertThat(row.get("description")).isNull();
        assertThat(row.get("opt_extract_knowledge_objects")).isEqualTo(true);
        assertThat(row.get("opt_build_ontology")).isEqualTo(true);
        assertThat(row.get("opt_generate_policy_objects")).isEqualTo(true);
    }

    @Test
    void blankTitleAndType_fallBackToDefaults() throws Exception {
        mvc.perform(multipart("/api/documents/upload").file(txt("notes.txt"))
                        .param("applicationId", newApp())
                        .param("documentType", "  ").param("title", "   ").param("description", "  "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentType").value("OTHER"))
                .andExpect(jsonPath("$.title").value("notes"))
                .andExpect(jsonPath("$.description").doesNotExist());
    }

    // ── Rejections: 400, nothing stored ──────────────────────────────────────

    @Test
    void invalidDocumentType_is400_andStoresNothing() throws Exception {
        String app = newApp();
        int rowsBefore = rowCount();

        mvc.perform(multipart("/api/documents/upload").file(txt("a.txt"))
                        .param("applicationId", app).param("documentType", "CONTRACT"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Validation Failed"))
                .andExpect(jsonPath("$.path").value("/api/documents/upload"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("BRD"),
                        org.hamcrest.Matchers.containsString("IMPLEMENTATION_PLAN"),
                        org.hamcrest.Matchers.containsString("POLICY_MANUAL"),
                        org.hamcrest.Matchers.containsString("REGULATION"),
                        org.hamcrest.Matchers.containsString("OTHER"))));

        assertThat(rowCount()).isEqualTo(rowsBefore);
        assertThat(documentStore.existsByApplicationId(app)).isFalse();   // nothing extracted/stored either
    }

    @Test
    void titleOver255_is400_andStoresNothing() throws Exception {
        String app = newApp();
        int rowsBefore = rowCount();

        mvc.perform(multipart("/api/documents/upload").file(txt("a.txt"))
                        .param("applicationId", app).param("title", "t".repeat(256)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("title")));

        assertThat(rowCount()).isEqualTo(rowsBefore);
        assertThat(documentStore.existsByApplicationId(app)).isFalse();
    }

    @Test
    void descriptionOver2000_is400_andStoresNothing() throws Exception {
        String app = newApp();
        int rowsBefore = rowCount();

        mvc.perform(multipart("/api/documents/upload").file(txt("a.txt"))
                        .param("applicationId", app).param("description", "d".repeat(2001)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("description")));

        assertThat(rowCount()).isEqualTo(rowsBefore);
    }

    @Test
    void nonBooleanFlag_is400() throws Exception {
        int rowsBefore = rowCount();

        mvc.perform(multipart("/api/documents/upload").file(txt("a.txt"))
                        .param("applicationId", newApp()).param("generateStructuredPolicyObjects", "maybe"))
                .andExpect(status().isBadRequest());

        assertThat(rowCount()).isEqualTo(rowsBefore);
    }

    // ── Other ingest paths are unchanged: they get the defaults ──────────────

    @Test
    void ingestDirectory_getsDefaults() throws Exception {
        String reservation = "RES-" + UUID.randomUUID();
        Path dir = Files.createDirectories(SOURCE_DIR.resolve(reservation));
        Files.writeString(dir.resolve("site-visit.txt"), "Site visit notes for the reservation.");

        mvc.perform(post("/api/documents/ingest-directory/{r}", reservation))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.indexed").value(1))
                .andExpect(jsonPath("$.failed").value(0));

        mvc.perform(get("/api/documents/{r}", reservation))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].status").value("INDEXED"))
                .andExpect(jsonPath("$[0].documentType").value("OTHER"))
                .andExpect(jsonPath("$[0].title").value("site-visit"))
                .andExpect(jsonPath("$[0].description").doesNotExist())
                .andExpect(jsonPath("$[0].extractKnowledgeObjects").value(true))
                .andExpect(jsonPath("$[0].buildOntology").value(true))
                .andExpect(jsonPath("$[0].generateStructuredPolicyObjects").value(true));
    }

    @Test
    void userKnowledge_getsDefaults() throws Exception {
        String cid = "CID-" + UUID.randomUUID();

        mvc.perform(multipart("/api/users/{cid}/knowledge", cid)
                        .file(new MockMultipartFile("document", "resume.txt", "text/plain",
                                "Ten years of grant administration experience.".getBytes(StandardCharsets.UTF_8)))
                        .param("text", "Prefers email contact."))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.textIndexStatus").value("INDEXED"))
                .andExpect(jsonPath("$.documentIndexStatus").value("INDEXED"));

        MvcResult res = mvc.perform(get("/api/documents/{cid}", cid)).andExpect(status().isOk()).andReturn();
        JsonNode docs = mapper.readTree(res.getResponse().getContentAsString());
        assertThat(docs).hasSize(2);   // the document and the indexed copy of the text entry
        List<String> titles = new ArrayList<>();
        for (JsonNode d : docs) {
            assertThat(d.get("documentType").asText()).isEqualTo("OTHER");
            assertThat(d.get("extractKnowledgeObjects").asBoolean()).isTrue();
            assertThat(d.get("buildOntology").asBoolean()).isTrue();
            assertThat(d.get("generateStructuredPolicyObjects").asBoolean()).isTrue();
            titles.add(d.get("title").asText());
        }
        assertThat(titles).contains("resume");
    }

    // ── OpenAPI ──────────────────────────────────────────────────────────────

    @Test
    void openApi_showsTheNewParametersAndFields() throws Exception {
        MvcResult res = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        JsonNode api = mapper.readTree(res.getResponse().getContentAsString());

        // request: the multipart form lists the new optional parameters
        JsonNode upload = api.at("/paths/~1api~1documents~1upload/post");
        JsonNode form = resolve(api, upload.at("/requestBody/content/multipart~1form-data/schema"));
        List<String> formFields = new ArrayList<>();
        form.path("properties").fieldNames().forEachRemaining(formFields::add);
        assertThat(formFields).contains("file", "applicationId", "documentType", "title", "description",
                "extractKnowledgeObjects", "buildOntology", "generateStructuredPolicyObjects",
                "generationRequestId", "version");
        // ...and they are NOT advertised as query-string parameters (a long description would
        // end up in the URL and in access logs)
        List<String> queryParams = new ArrayList<>();
        upload.path("parameters").forEach(p -> queryParams.add(p.path("name").asText()));
        assertThat(queryParams).doesNotContain("documentType", "title", "description",
                "extractKnowledgeObjects", "buildOntology", "generateStructuredPolicyObjects", "applicationId",
                "generationRequestId", "version");
        // only the file is required
        List<String> required = new ArrayList<>();
        form.path("required").forEach(n -> required.add(n.asText()));
        assertThat(required).containsExactly("file");

        JsonNode type = form.path("properties").path("documentType");
        List<String> allowed = new ArrayList<>();
        type.path("enum").forEach(n -> allowed.add(n.asText()));
        assertThat(allowed).containsExactly("BRD", "IMPLEMENTATION_PLAN", "POLICY_MANUAL", "REGULATION", "OTHER");
        assertThat(form.path("properties").path("title").path("maxLength").asInt()).isEqualTo(255);
        assertThat(form.path("properties").path("description").path("maxLength").asInt()).isEqualTo(2000);
        assertThat(form.path("properties").path("buildOntology").path("default").asBoolean()).isTrue();

        // responses: both DTOs expose the new fields
        for (String schema : List.of("IngestResult", "DocumentSummary")) {
            JsonNode props = api.at("/components/schemas/" + schema + "/properties");
            List<String> names = new ArrayList<>();
            props.fieldNames().forEachRemaining(names::add);
            assertThat(names).as(schema).contains("documentType", "title", "description",
                    "extractKnowledgeObjects", "buildOntology", "generateStructuredPolicyObjects",
                    "generationRequestId", "version",
                    // existing fields are still there
                    "documentId", "applicationId", "fileName", "mimeType", "charCount", "chunkCount", "pageCount");
        }
        assertThat(api.at("/components/schemas/DocumentSummary/properties/status").isMissingNode()).isFalse();
        assertThat(api.at("/components/schemas/DocumentSummary/properties/latest").isMissingNode()).isFalse();

        // both list endpoints accept the new filters
        for (String path : List.of("/api/documents", "/api/documents/{applicationId}")) {
            JsonNode list = api.at("/paths/" + path.replace("/", "~1") + "/get");
            List<String> params = new ArrayList<>();
            list.path("parameters").forEach(pn -> params.add(pn.path("name").asText()));
            assertThat(params).as(path).contains("generationRequestId", "latestOnly");
        }

        // chat and question answering can opt in to older versions
        assertThat(api.at("/components/schemas/ChatRequest/properties").has("includeAllVersions")).isTrue();
        assertThat(api.at("/components/schemas/SupplementalQuestionRequest/properties").has("includeAllVersions")).isTrue();
    }

    // ── generationRequestId and versions ─────────────────────────────────────

    /** Uploads a small text file. Extra args are alternating request parameter names and values. */
    private MvcResult send(String app, String type, String title, String... extraNameValuePairs) throws Exception {
        MockHttpServletRequestBuilder request = multipart("/api/documents/upload")
                .file(txt("x.txt")).param("applicationId", app);
        if (type != null)  request.param("documentType", type);
        if (title != null) request.param("title", title);
        for (int i = 0; i < extraNameValuePairs.length; i += 2) {
            request.param(extraNameValuePairs[i], extraNameValuePairs[i + 1]);
        }
        return mvc.perform(request).andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    /** Asserts HTTP 200 and returns the parsed body. */
    private JsonNode ok(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return json(result);
    }

    private JsonNode list(String path, String... queryNameValuePairs) throws Exception {
        MockHttpServletRequestBuilder request = get(path);
        for (int i = 0; i < queryNameValuePairs.length; i += 2) {
            request.param(queryNameValuePairs[i], queryNameValuePairs[i + 1]);
        }
        return ok(mvc.perform(request).andReturn());
    }

    @Test
    void generationRequestId_isStored_returned_andUsableAsAListFilter() throws Exception {
        String app  = newApp();
        String genA = "GEN-A-" + UUID.randomUUID();
        String genB = "GEN-B-" + UUID.randomUUID();

        JsonNode a    = ok(send(app, "BRD", "Funding BRD", "generationRequestId", "  " + genA + "  "));
        ok(send(app, "IMPLEMENTATION_PLAN", "Funding plan", "generationRequestId", genA));
        JsonNode b    = ok(send(app, "POLICY_MANUAL", "Manual", "generationRequestId", genB));
        JsonNode none = ok(send(app, "REGULATION", "Reg"));

        // returned by the upload, trimmed; null when not supplied
        assertThat(a.get("generationRequestId").asText()).isEqualTo(genA);
        assertThat(none.get("generationRequestId").isNull()).isTrue();

        // stored in the database row
        assertThat(jdbc.queryForObject("SELECT generation_request_id FROM indexed_document WHERE document_id = ?",
                String.class, a.get("documentId").asText())).isEqualTo(genA);

        // filter on the per-application list
        JsonNode onlyA = list("/api/documents/" + app, "generationRequestId", genA);
        assertThat(onlyA).hasSize(2);
        onlyA.forEach(row -> assertThat(row.get("generationRequestId").asText()).isEqualTo(genA));

        // a padded filter value is trimmed; a blank one means "no filter"; an unknown one matches nothing
        JsonNode padded = list("/api/documents/" + app, "generationRequestId", "  " + genB + " ");
        assertThat(padded).hasSize(1);
        assertThat(padded.get(0).get("documentId").asText()).isEqualTo(b.get("documentId").asText());
        assertThat(list("/api/documents/" + app, "generationRequestId", "   ")).hasSize(4);
        assertThat(list("/api/documents/" + app, "generationRequestId", "GEN-NOPE")).isEmpty();

        // the unfiltered list returns the field for every row (null when none)
        JsonNode all = list("/api/documents/" + app);
        assertThat(all).hasSize(4);
        all.forEach(row -> assertThat(row.has("generationRequestId")).isTrue());

        // and the all-applications endpoint filters too
        assertThat(list("/api/documents", "generationRequestId", genA)).hasSize(2);
    }

    @Test
    void generationRequestId_groupsDocumentsAcrossApplications() throws Exception {
        String gen = "GEN-" + UUID.randomUUID();
        ok(send(newApp(), "BRD", "BRD", "generationRequestId", gen));
        ok(send(newApp(), "IMPLEMENTATION_PLAN", "Plan", "generationRequestId", gen));

        JsonNode rows = list("/api/documents", "generationRequestId", gen);
        assertThat(rows).hasSize(2);
        Set<String> types = new TreeSet<>();
        rows.forEach(r -> types.add(r.get("documentType").asText()));
        assertThat(types).containsExactly("BRD", "IMPLEMENTATION_PLAN");
    }

    @Test
    void versions_areNumberedPerDocument_applicationTypeAndTitleIgnoringCase() throws Exception {
        String app = newApp();

        assertThat(ok(send(app, "BRD", "Funding BRD")).get("version").asInt()).isEqualTo(1);
        assertThat(ok(send(app, "BRD", "Funding BRD")).get("version").asInt()).isEqualTo(2);
        assertThat(ok(send(app, "BRD", "FUNDING brd")).get("version").asInt()).isEqualTo(3);   // only the case differs

        // a different title, type or application is a different document: each starts at 1
        assertThat(ok(send(app, "BRD", "Budget BRD")).get("version").asInt()).isEqualTo(1);
        assertThat(ok(send(app, "IMPLEMENTATION_PLAN", "Funding BRD")).get("version").asInt()).isEqualTo(1);
        assertThat(ok(send(newApp(), "BRD", "Funding BRD")).get("version").asInt()).isEqualTo(1);

        JsonNode rows = list("/api/documents/" + app);
        assertThat(rows).hasSize(5);
        int fundingBrdRows = 0;
        for (JsonNode row : rows) {
            boolean isFundingBrd = "BRD".equals(row.get("documentType").asText())
                    && "funding brd".equalsIgnoreCase(row.get("title").asText());
            if (isFundingBrd) {
                fundingBrdRows++;
                // only the newest version of the document is "latest"
                assertThat(row.get("latest").asBoolean()).as("version " + row.get("version")).isEqualTo(row.get("version").asInt() == 3);
            } else {
                assertThat(row.get("version").asInt()).isEqualTo(1);
                assertThat(row.get("latest").asBoolean()).isTrue();
            }
        }
        assertThat(fundingBrdRows).isEqualTo(3);

        // latestOnly keeps one row per document: Funding BRD v3, Budget BRD v1, Funding BRD (plan) v1
        JsonNode latest = list("/api/documents/" + app, "latestOnly", "true");
        assertThat(latest).hasSize(3);
        latest.forEach(row -> assertThat(row.get("latest").asBoolean()).isTrue());
        assertThat(list("/api/documents", "latestOnly", "true").size()).isGreaterThanOrEqualTo(3);
    }

    @Test
    void latestOnly_alsoWorksOnTheAllApplicationsList_andRespectsTheOtherFilter() throws Exception {
        String gen = "GEN-" + UUID.randomUUID();
        String app = newApp();
        ok(send(app, "BRD", "Funding BRD", "generationRequestId", gen));                    // v1, superseded
        JsonNode v2 = ok(send(app, "BRD", "Funding BRD", "generationRequestId", gen));      // v2, latest

        assertThat(list("/api/documents", "generationRequestId", gen)).hasSize(2);
        JsonNode latestOnly = list("/api/documents", "generationRequestId", gen, "latestOnly", "true");
        assertThat(latestOnly).hasSize(1);
        assertThat(latestOnly.get(0).get("documentId").asText()).isEqualTo(v2.get("documentId").asText());
        assertThat(latestOnly.get(0).get("version").asInt()).isEqualTo(2);
    }

    @Test
    void explicitVersion_isUsed_andTheNextAutomaticVersionContinuesAfterIt() throws Exception {
        String app = newApp();

        assertThat(ok(send(app, "BRD", "Funding BRD", "version", "5")).get("version").asInt()).isEqualTo(5);
        assertThat(ok(send(app, "BRD", "Funding BRD")).get("version").asInt()).isEqualTo(6);

        // a version that is still free may be filled in later, even though it is not the newest
        JsonNode v2 = ok(send(app, "BRD", "Funding BRD", "version", "2"));
        assertThat(v2.get("version").asInt()).isEqualTo(2);
        JsonNode row = null;
        for (JsonNode r : list("/api/documents/" + app)) {
            if (r.get("documentId").asText().equals(v2.get("documentId").asText())) row = r;
        }
        assertThat(row).isNotNull();
        assertThat(row.get("latest").asBoolean()).isFalse();
    }

    @Test
    void explicitVersionThatAlreadyExists_is409_andStoresNothing() throws Exception {
        String app = newApp();
        ok(send(app, "BRD", "Funding BRD", "version", "2"));
        int rowsBefore = rowCount();
        int listedBefore = list("/api/documents/" + app).size();

        // same document, title in different case: still the same document
        MvcResult conflict = send(app, "BRD", "FUNDING BRD", "version", "2");

        assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
        JsonNode body = json(conflict);
        assertThat(body.get("status").asInt()).isEqualTo(409);
        assertThat(body.get("error").asText()).isEqualTo("Conflict");
        assertThat(body.get("path").asText()).isEqualTo("/api/documents/upload");
        assertThat(body.get("message").asText()).contains("Version 2").contains("Omit 'version'");

        assertThat(rowCount()).isEqualTo(rowsBefore);
        assertThat(list("/api/documents/" + app)).hasSize(listedBefore);
    }

    @Test
    void sameVersionNumberOnADifferentDocument_isFine() throws Exception {
        String app = newApp();
        ok(send(app, "BRD", "Funding BRD", "version", "3"));

        assertThat(ok(send(app, "BRD", "Budget BRD", "version", "3")).get("version").asInt()).isEqualTo(3);
        assertThat(ok(send(app, "IMPLEMENTATION_PLAN", "Funding BRD", "version", "3")).get("version").asInt()).isEqualTo(3);
        assertThat(ok(send(newApp(), "BRD", "Funding BRD", "version", "3")).get("version").asInt()).isEqualTo(3);
    }

    @Test
    void invalidVersionAndGenerationRequestId_are400_andStoreNothing() throws Exception {
        String app = newApp();
        int rowsBefore = rowCount();

        for (String bad : new String[] {"0", "-1", "abc", "1.5"}) {
            assertThat(send(app, "BRD", "T", "version", bad).getResponse().getStatus()).as("version=" + bad).isEqualTo(400);
        }
        MvcResult tooLong = send(app, "BRD", "T", "generationRequestId", "g".repeat(129));
        assertThat(tooLong.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(tooLong).get("message").asText()).contains("generationRequestId");

        assertThat(rowCount()).isEqualTo(rowsBefore);
        assertThat(documentStore.existsByApplicationId(app)).isFalse();
    }

    @Test
    void failedAttempts_neverUseUpAVersionNumber_andNeverCountAsLatest() throws Exception {
        String app = newApp();
        // three failed attempts at the same document, like the startup indexer leaves behind,
        // one of them even carrying a version value
        for (int i = 0; i < 3; i++) {
            jdbc.update("INSERT INTO indexed_document (document_id, application_id, document_type, title, file_name, "
                    + "status, created_at, error_message) VALUES (?,?,?,?,?,?,now(),?)",
                    "failed-" + UUID.randomUUID(), app, "BRD", "Funding BRD", "x.txt", "FAILED", "milvus down");
        }
        jdbc.update("INSERT INTO indexed_document (document_id, application_id, document_type, title, file_name, "
                + "status, created_at, error_message, version) VALUES (?,?,?,?,?,?,now(),?,?)",
                "failed-" + UUID.randomUUID(), app, "BRD", "Funding BRD", "x.txt", "FAILED", "milvus down", 5);

        // the first real upload is version 1, and an explicit 5 is still free
        assertThat(ok(send(app, "BRD", "Funding BRD")).get("version").asInt()).isEqualTo(1);
        assertThat(ok(send(app, "BRD", "Funding BRD", "version", "5")).get("version").asInt()).isEqualTo(5);

        JsonNode rows = list("/api/documents/" + app);
        assertThat(rows).hasSize(6);
        int latestCount = 0;
        for (JsonNode row : rows) {
            if ("FAILED".equals(row.get("status").asText())) {
                assertThat(row.get("latest").asBoolean()).isFalse();
            } else if (row.get("latest").asBoolean()) {
                latestCount++;
                assertThat(row.get("version").asInt()).isEqualTo(5);
            }
        }
        assertThat(latestCount).isEqualTo(1);
        assertThat(list("/api/documents/" + app, "latestOnly", "true")).hasSize(1);
    }

    @Test
    void supersededDocumentIds_areTheOlderIndexedVersions_inTheRequestedScopeOnly() throws Exception {
        String app = newApp();
        String otherApp = newApp();
        String v1 = ok(send(app, "BRD", "Funding BRD")).get("documentId").asText();
        String v2 = ok(send(app, "BRD", "Funding BRD")).get("documentId").asText();
        String v3 = ok(send(app, "BRD", "Funding BRD")).get("documentId").asText();
        String other = ok(send(otherApp, "BRD", "Funding BRD")).get("documentId").asText();

        assertThat(registry.supersededDocumentIds(app)).containsExactlyInAnyOrder(v1, v2);
        assertThat(registry.supersededDocumentIds(otherApp)).isEmpty();
        // blank / null means every application
        assertThat(registry.supersededDocumentIds(null)).contains(v1, v2).doesNotContain(v3, other);
        assertThat(registry.supersededDocumentIds("  ")).contains(v1, v2).doesNotContain(v3, other);
    }

    @Test
    void aNewerVersionThatFailed_doesNotSupersedeTheOlderOne() throws Exception {
        String app = newApp();
        String v1 = ok(send(app, "BRD", "Funding BRD")).get("documentId").asText();
        // v2 was attempted but failed: no version, status FAILED
        jdbc.update("INSERT INTO indexed_document (document_id, application_id, document_type, title, file_name, "
                + "status, created_at, error_message) VALUES (?,?,?,?,?,?,now(),?)",
                "failed-" + UUID.randomUUID(), app, "BRD", "Funding BRD", "x.txt", "FAILED", "embedding failed");

        assertThat(registry.supersededDocumentIds(app)).isEmpty();      // v1 is still what retrieval uses
        JsonNode latest = list("/api/documents/" + app, "latestOnly", "true");
        assertThat(latest).hasSize(1);
        assertThat(latest.get(0).get("documentId").asText()).isEqualTo(v1);
    }

    @Test
    void simultaneousUploadsOfTheSameDocument_getDistinctVersions() throws Exception {
        String app = newApp();
        int uploads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(uploads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (int i = 0; i < uploads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return send(app, "BRD", "Concurrent BRD");
                }));
            }
            start.countDown();

            Set<Integer> versions = new TreeSet<>();
            for (Future<MvcResult> future : futures) {
                MvcResult result = future.get(120, TimeUnit.SECONDS);
                assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
                versions.add(json(result).get("version").asInt());
            }
            assertThat(versions).containsExactly(1, 2, 3, 4, 5, 6);   // no number handed out twice
        } finally {
            pool.shutdownNow();
        }

        assertThat(list("/api/documents/" + app, "latestOnly", "true")).hasSize(1);
        assertThat(list("/api/documents/" + app, "latestOnly", "true").get(0).get("version").asInt()).isEqualTo(6);
    }

    /**
     * Deterministic proof that registrations of the same document are serialized. The test above
     * fires real uploads at the same time, but they finish so quickly that it can pass without any
     * locking. Here one registration is held open inside its transaction; a second registration of
     * the same document must wait for it and then take the NEXT version, instead of reading the same
     * "highest version" and colliding.
     */
    @Test
    void aRegistrationWaitsForAnotherInFlightRegistrationOfTheSameDocument() throws Exception {
        String app = newApp();
        org.springframework.transaction.support.TransactionTemplate tx =
                new org.springframework.transaction.support.TransactionTemplate(txManager);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch firstHoldsTheLock = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        try {
            Future<Integer> first = pool.submit(() -> tx.execute(status -> {
                int version = registry.register(lockedBrd(app, "doc-first"), null).version();  // joins this tx
                firstHoldsTheLock.countDown();
                try {
                    releaseFirst.await(60, TimeUnit.SECONDS);       // keep the transaction open
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return version;
            }));
            assertThat(firstHoldsTheLock.await(60, TimeUnit.SECONDS)).isTrue();

            Future<Integer> second = pool.submit(() -> registry.register(lockedBrd(app, "doc-second"), null).version());

            Thread.sleep(1500);                                      // plenty of time to run, if it were not blocked
            assertThat(second.isDone()).as("second registration must be waiting for the first").isFalse();

            releaseFirst.countDown();
            assertThat(first.get(60, TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(second.get(60, TimeUnit.SECONDS)).isEqualTo(2);
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
    }

    /** A different document is not blocked by the one that is held open. */
    @Test
    void aRegistrationOfADifferentDocumentIsNotBlocked() throws Exception {
        String app = newApp();
        org.springframework.transaction.support.TransactionTemplate tx =
                new org.springframework.transaction.support.TransactionTemplate(txManager);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch firstHoldsTheLock = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        try {
            Future<Integer> first = pool.submit(() -> tx.execute(status -> {
                int version = registry.register(lockedBrd(app, "doc-held"), null).version();
                firstHoldsTheLock.countDown();
                try {
                    releaseFirst.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return version;
            }));
            assertThat(firstHoldsTheLock.await(60, TimeUnit.SECONDS)).isTrue();

            IngestResult otherDocument = new IngestResult("doc-other-" + UUID.randomUUID(), app, "x.txt", "text/plain",
                    10, 1, 1, com.example.agent.persistence.DocumentType.BRD, "A Different BRD", null,
                    true, true, true, null, null);
            Future<Integer> second = pool.submit(() -> registry.register(otherDocument, null).version());

            assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo(1);   // finished while the first is still open
            releaseFirst.countDown();
            assertThat(first.get(60, TimeUnit.SECONDS)).isEqualTo(1);
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
    }

    private static IngestResult lockedBrd(String app, String idPrefix) {
        return new IngestResult(idPrefix + "-" + UUID.randomUUID(), app, "x.txt", "text/plain", 10, 1, 1,
                com.example.agent.persistence.DocumentType.BRD, "Locked BRD", null, true, true, true, null, null);
    }

    // ── Callers that send none of the new fields ─────────────────────────────

    @Test
    void uploadWithoutTheNewFields_stillWorks_andGetsVersion1() throws Exception {
        String app = newApp();

        mvc.perform(multipart("/api/documents/upload").file(txt("Old Caller.txt")).param("applicationId", app))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.generationRequestId").doesNotExist());

        mvc.perform(get("/api/documents/{app}", app))
                .andExpect(jsonPath("$[0].version").value(1))
                .andExpect(jsonPath("$[0].latest").value(true))
                .andExpect(jsonPath("$[0].generationRequestId").doesNotExist());
    }

    @Test
    void changedFileReIngestedFromTheDirectory_becomesTheNextVersion_andAnUnchangedOneIsSkipped() throws Exception {
        String reservation = "RES-" + UUID.randomUUID();
        Path dir = Files.createDirectories(SOURCE_DIR.resolve(reservation));
        Path file = dir.resolve("plan.txt");

        Files.writeString(file, "Version one of the implementation plan.");
        mvc.perform(post("/api/documents/ingest-directory/{r}", reservation))
                .andExpect(jsonPath("$.indexed").value(1)).andExpect(jsonPath("$.failed").value(0));

        Files.writeString(file, "Version two of the implementation plan, with changes.");
        mvc.perform(post("/api/documents/ingest-directory/{r}", reservation))
                .andExpect(jsonPath("$.indexed").value(1)).andExpect(jsonPath("$.skipped").value(0));

        mvc.perform(post("/api/documents/ingest-directory/{r}", reservation))   // nothing changed since
                .andExpect(jsonPath("$.indexed").value(0)).andExpect(jsonPath("$.skipped").value(1));

        JsonNode rows = list("/api/documents/" + reservation);
        assertThat(rows).hasSize(2);
        Set<Integer> versions = new TreeSet<>();
        rows.forEach(r -> versions.add(r.get("version").asInt()));
        assertThat(versions).containsExactly(1, 2);   // the indexer's second registration kept each version
        JsonNode latest = list("/api/documents/" + reservation, "latestOnly", "true");
        assertThat(latest).hasSize(1);
        assertThat(latest.get(0).get("version").asInt()).isEqualTo(2);
    }

    private static JsonNode resolve(JsonNode root, JsonNode node) {
        if (node.has("$ref")) {
            String ref = node.get("$ref").asText();           // "#/components/schemas/Name"
            return root.at(ref.substring(1));
        }
        return node;
    }
}
