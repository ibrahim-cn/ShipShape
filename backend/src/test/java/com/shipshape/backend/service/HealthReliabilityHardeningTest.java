package com.shipshape.backend.service;

import com.shipshape.backend.dto.FileAnalysisStatus;
import com.shipshape.backend.dto.Finding;
import com.shipshape.backend.dto.ProjectContext;
import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.dto.ProjectFileType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealthReliabilityHardeningTest {
    private final DockerfileAnalysisService docker = new DockerfileAnalysisService();
    private final HealthReliabilityAnalysisService service = new HealthReliabilityAnalysisService(new ComposeAnalysisService(), docker);
    private static final String PROD = "application-prod.properties", MODE = "server.shutdown=graceful\n",
            TIME = "spring.lifecycle.timeout-per-shutdown-phase=", WEB = "management.endpoints.web.exposure.", H = "management.endpoint.health.";

    private ProjectFile file(String path, String text) {
        var type = path.endsWith("compose.yml") ? ProjectFileType.COMPOSE : path.endsWith("Dockerfile") ? ProjectFileType.DOCKERFILE : ProjectFileType.CONFIG;
        return new ProjectFile(path, type, text.getBytes(StandardCharsets.UTF_8).length, true, text);
    }
    private List<Finding> run(ProjectFile... files) { return service.analyze(new ProjectContext("upload", "test", List.of(files))); }
    private void expect(List<Finding> fs, String id, String status, String path, Integer line) {
        var matching = fs.stream().filter(f -> id.equals(f.getRuleId()) && path.equals(f.getFilePath())).toList();
        assertEquals(1, matching.size(), id + " @ " + path);
        assertEquals(status, matching.get(0).getStatus(), id);
        if (line != null) assertEquals(line, matching.get(0).getLineNumber(), id);
    }
    private void spring(String text, String id, String status, int line) { expect(run(file(PROD,text)),id,status,PROD,line); }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void independentCandidates(boolean reverse) {
        var a=file(PROD,MODE); var b=file("application-production.properties",TIME+"10s");
        var fs=reverse?run(b,a):run(a,b);
        expect(fs,"HEALTH-004","NOT_CHECKED",a.path(),1);
        expect(fs,"HEALTH-004","NOT_CHECKED",b.path(),null);
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void overlayAndIrrelevantMalformedSibling(boolean reverse) {
        var a=file("application.properties","server.shutdown=immediate\n"+TIME+"5s"); var b=file(PROD,MODE);
        var dev=file("application-dev.yml","bad: [");
        var fs=reverse?run(dev,b,a):run(a,b,dev);
        expect(fs,"HEALTH-004","PASS",a.path(),2);
    }
    @Test void laterActiveDocumentWins() {
        var f=file("application.properties","spring.profiles.active=dev\n#---\nspring.profiles.active=prod\n"+MODE+TIME+"5s");
        expect(run(f),"HEALTH-004","PASS",f.path(),5);
    }
    @ParameterizedTest @ValueSource(strings={"spring.config.activate.on-profile=${P}", "spring.config.activate.on-cloud-platform=cloud_foundry"})
    void unknownConditionalOverlay(String condition) {
        spring(MODE+TIME+"10s\n#---\n"+condition+"\nserver.shutdown=immediate","HEALTH-004","NOT_CHECKED",4);
    }
    @Test void explicitExposureDecisions() {
        spring(WEB+"include=*\n"+WEB+"exclude=health","HEALTH-001","WARNING",2);
        spring(WEB+"include=health\nmanagement.endpoints.access.default=none\n"+H+"access=read-only","HEALTH-001","PASS",1);
        spring(WEB+"include=health\nmanagement.endpoints.enabled-by-default=false","HEALTH-001","WARNING",2);
        spring(WEB+"include=health\nmanagement.endpoints.enabled-by-default=false\n"+H+"enabled=true","HEALTH-001","PASS",1);
        spring(WEB+"include=health\n"+H+"access=read-only\nmanagement.endpoints.access.max-permitted=none","HEALTH-001","WARNING",3);
    }
    @Test void legacyHealthOverrideDoesNotHideCurrentGlobalAccess() {
        spring(WEB+"include=health\n"+H+"enabled=true\nmanagement.endpoints.access.default=none",
                "HEALTH-001","NOT_CHECKED",3);
    }
    @Test void managementPortAndProbeBoundaries() {
        spring(WEB+"include=health\nmanagement.server.port=-1","HEALTH-001","WARNING",2);
        spring(WEB+"include=health\nmanagement.server.port=65536","HEALTH-001","NOT_CHECKED",2);
        spring(H+"probes.enabled=true\nmanagement.health.readinessstate.enabled=false","HEALTH-002","WARNING",2);
        spring(H+"probes.enabled=true\nmanagement.health.livenessstate.enabled=maybe","HEALTH-002","NOT_CHECKED",2);
        spring("server.shutdown=unsupported","HEALTH-004","NOT_CHECKED",1);
    }
    @Test void probeListAndDisablement() {
        spring(H+"group.liveness.include=livenessState\n"+H+"group.readiness.include=,","HEALTH-002","WARNING",2);
        spring(H+"probes.enabled=false\n"+H+"probes.add-additional-paths=${PATHS}","HEALTH-002","WARNING",1);
        var f=file("application-prod.yml",H+"group.readiness.include: [readinessState]\n"+H+"group.liveness.include: []");
        expect(run(f),"HEALTH-002","WARNING",f.path(),2);
    }
    @ParameterizedTest @ValueSource(strings={"show-details","show-components"})
    void disclosure(String name) {
        spring(H+name+"=always\n"+H+"roles=${ROLES}","HEALTH-003","WARNING",1);
        String prefix=H+"show-details=never\n"+H+"show-components=never\n"+H+"group.readiness."+name+"=";
        spring(prefix+"always","HEALTH-003","WARNING",3);
        spring(prefix+"${LEVEL}","HEALTH-003","NOT_CHECKED",3);
        spring(prefix+"when-authorized","HEALTH-003","NOT_CHECKED",3);
        spring(prefix+"never","HEALTH-003","PASS",1);
    }
    @ParameterizedTest @CsvSource({"5000,PASS","1d,PASS","7d,PASS","8d,WARNING","0,WARNING","604800001,WARNING","${TIME},NOT_CHECKED"})
    void springTime(String value,String status) {spring(MODE+TIME+value,"HEALTH-004",status,2);}

    @ParameterizedTest @CsvSource({"30s,2s,5s,PASS","2.5s,1s,1s,PASS","168h,1.001ms,1s,PASS","168h0.000000001s,1s,1s,WARNING",
            "PT30S,PT5S,1s,WARNING","${INTERVAL},1s,1s,NOT_CHECKED","1s,1000ms,1s,WARNING","999999999999h,1s,1s,WARNING"})
    void pairedTiming(String interval,String timeout,String startup,String status) {
        var c=file("compose.yml","services:\n  app:\n    healthcheck: {test: [CMD, probe], interval: \""+interval+"\", timeout: \""+timeout+"\", start_period: 30s, start_interval: "+startup+"}");
        var d=file("Dockerfile","FROM a:1\nHEALTHCHECK --interval="+interval+" --timeout="+timeout+" --start-period=30s --start-interval="+startup+" CMD probe");
        var fs=run(c,d);expect(fs,"RELIABILITY-001",status,c.path(),3);expect(fs,"RELIABILITY-001",status,d.path(),2);
    }
    @Test void retriesAloneDoNotEstablishTiming() {
        expect(run(file("compose.yml","services:\n  a:\n    healthcheck: {test: [CMD, probe], retries: 3}")),"RELIABILITY-001","NOT_CHECKED","compose.yml",3);
        expect(run(file("Dockerfile","FROM a:1\nHEALTHCHECK --retries=3 CMD probe")),"RELIABILITY-001","NOT_CHECKED","Dockerfile",2);
    }
    @ParameterizedTest @CsvSource(delimiter='|',value={"[]|WARNING|NOT_CHECKED","[ ]|WARNING|NOT_CHECKED","[\"probe\"]|PASS|PASS","probe|PASS|PASS"})
    void execTests(String command,String declaration,String timing) {
        var d=file("Dockerfile","FROM a:1\nHEALTHCHECK --interval=30s --timeout=5s CMD "+command+"\nRUN <<EOF\nHEALTHCHECK NONE\nEOF");
        expect(docker.analyze(d.path(),d.content()).getFindings(),"DOCKER-008",declaration,d.path(),2);
        expect(run(d),"RELIABILITY-001",timing,d.path(),2);
    }
    @ParameterizedTest @CsvSource(delimiter='|',value={"probe|PASS","[CMD, \"${CHECK}\"]|NOT_CHECKED","[CMD, \"$CHECK\"]|NOT_CHECKED","[CMD, \"$$CHECK\"]|PASS","[NONE]|WARNING","[]|NOT_CHECKED"})
    void targetState(String test,String status) {
        var c=file("compose.yml","services:\n  app:\n    depends_on:\n      db: {condition: service_healthy}\n  db: {healthcheck: {test: "+test+"}}");
        expect(run(c),"RELIABILITY-002",status,c.path(),4);
    }
    @ParameterizedTest @ValueSource(strings={"[db]","{db: {condition: service_started}}","{db: {condition: service_completed_successfully}}"})
    void nonHealthDependency(String value) {
        expect(run(file("compose.yml","services:\n  app:\n    depends_on: "+value+"\n  db: {}")),"RELIABILITY-002","NOT_CHECKED","compose.yml",3);
    }
    @ParameterizedTest @CsvSource(delimiter='|',value={"mem_limit: 0.5g|PASS","mem_limit: 999999999999t|WARNING","mem_limit: '9223372036854775807'|PASS","mem_limit: '9223372036854775808'|WARNING","mem_limit: 0.1b|WARNING","cpus: '${CPUS}'|NOT_CHECKED","cpus: {}|NOT_CHECKED","cpus: 0|WARNING","cpus: 1024|PASS","cpus: 1024.01|WARNING","pids_limit: 1000000|PASS","pids_limit: 1000001|WARNING","pids_limit: 0|WARNING","cpus: 1, deploy: {resources: {limits: {cpus: 2}}}|WARNING","mem_limit: 0.5g, deploy: {resources: {limits: {memory: 512m}}}|PASS"})
    void resourceQuantities(String declaration,String status) {
        expect(run(file("compose.yml","services:\n  app: {"+declaration+"}")),"RELIABILITY-003",status,"compose.yml",2);
    }
    @Test void longFileShortDeclarationAndOptionLimit() {
        expect(run(file("Dockerfile","FROM a:1\n#"+"x".repeat(4097)+"\nHEALTHCHECK --interval=30s --timeout=2s CMD probe")),"RELIABILITY-001","PASS","Dockerfile",3);
        expect(run(file("Dockerfile","FROM a:1\nHEALTHCHECK "+"--retries=3 ".repeat(129)+"CMD probe")),"HEALTH_RELIABILITY.LIMIT","NOT_CHECKED","Dockerfile",2);
    }
    @Test void inventoryAfterFindingCap() {
        var h=new HealthReliabilityProjectAnalyzer(service);
        StringBuilder c=new StringBuilder("services:\n");for(int i=0;i<100;i++) c.append("  app").append(i).append(": {}\n");
        try(var pipeline=new ProjectAnalysisService(new ProjectInputService(),List.of(h))) {
            var result=pipeline.analyzeFiles(List.of(part("a/compose.yml",c.toString()),part("b/compose.yml",c.toString()),part("Dockerfile","FROM a:1")),"inventory");
            assertTrue(result.incompleteModules().contains("HEALTH_RELIABILITY"));
            assertEquals(List.of(FileAnalysisStatus.ANALYZED,FileAnalysisStatus.NOT_ANALYZED,FileAnalysisStatus.NOT_ANALYZED),result.inventory().stream().map(i->i.analysisStatus()).toList());
        }
    }
    private MockMultipartFile part(String name,String text){return new MockMultipartFile("files",name,"text/plain",text.getBytes(StandardCharsets.UTF_8));}
}
