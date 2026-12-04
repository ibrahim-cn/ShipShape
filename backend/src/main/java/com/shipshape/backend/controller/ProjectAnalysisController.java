package com.shipshape.backend.controller;

import com.shipshape.backend.dto.ProjectAnalysisResponse;
import com.shipshape.backend.exception.BadRequestException;
import com.shipshape.backend.service.ProjectAnalysisService;
import com.shipshape.backend.service.ProjectUploadLease;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
public class ProjectAnalysisController {

    private final ProjectAnalysisService projectAnalysisService;

    public ProjectAnalysisController(ProjectAnalysisService projectAnalysisService) {
        this.projectAnalysisService = projectAnalysisService;
    }

    @PostMapping(value = "/api/projects/analyze/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ProjectAnalysisResponse analyzeProjectFiles(
            @RequestPart("files") List<MultipartFile> files,
            @RequestParam(value = "projectName", required = false) String projectName,
            @RequestAttribute(ProjectUploadLease.ATTRIBUTE) ProjectUploadLease lease
    ) {
        return projectAnalysisService.analyzeFiles(files, projectName, lease);
    }

    @PostMapping(value = "/api/projects/analyze/zip", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ProjectAnalysisResponse analyzeProjectArchive(
            @RequestPart("archive") List<MultipartFile> archives,
            @RequestParam(value = "projectName", required = false) String projectName,
            @RequestAttribute(ProjectUploadLease.ATTRIBUTE) ProjectUploadLease lease
    ) {
        if (archives.size() != 1) throw new BadRequestException("Supply exactly one ZIP archive");
        return projectAnalysisService.analyzeArchive(archives.get(0), projectName, lease);
    }
}
