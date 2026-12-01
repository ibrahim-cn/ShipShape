# Spring Boot configuration fixtures

These projects are synthetic uploads, not executable applications. The risky and corrected projects model the same application directory with a base properties file, a multi-document `prod` YAML variant, and an independent `dev` variant. The corrected production overlays override risky base settings and leave the development configuration outside the production assessment.

The regression uploads add a same-directory property conflict, unresolved values, an external import and malformed YAML. None of their literals are real credentials, URLs to active services, or runtime inputs.

Use the fixture-relative path as the multipart filename. The Git policy is stored as `.gitignore.fixture` and uploaded as `.gitignore` so local Git does not hide the fixture files.
