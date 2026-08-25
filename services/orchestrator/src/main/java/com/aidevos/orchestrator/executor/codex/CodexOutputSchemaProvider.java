package com.aidevos.orchestrator.executor.codex;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

@Component
public class CodexOutputSchemaProvider {

	private Path schemaPath;
	private Path analysisSchemaPath;
	private Path proposalSchemaPath;

	@PostConstruct
	void initialize() throws IOException {
		schemaPath = Files.createTempFile("ai-dev-os-codex-result-", ".json");
		Files.writeString(schemaPath, """
			{
			  "type": "object",
			  "additionalProperties": false,
			  "required": ["summary", "changedFiles", "tests", "risks"],
			  "properties": {
			    "summary": {"type": "string"},
			    "changedFiles": {"type": "array", "items": {"type": "string"}},
			    "tests": {"type": "array", "items": {"type": "string"}},
			    "risks": {"type": "array", "items": {"type": "string"}}
			  }
			}
			""");
		analysisSchemaPath = Files.createTempFile("ai-dev-os-analysis-result-", ".json");
		Files.writeString(analysisSchemaPath, """
			  {
			    "type": "object",
			    "additionalProperties": false,
			    "required": [
			      "schemaVersion",
			      "summary",
			      "findings",
			      "recommendations"
			    ],
			    "properties": {
			      "schemaVersion": {
			        "type": "string"
			      },
			      "summary": {
			        "type": "string"
			      },
			      "findings": {
			        "type": "array",
			        "items": {
			          "type": "object",
			          "additionalProperties": false,
			          "required": [
			            "findingId",
			            "title",
			            "summary",
			            "category",
			            "severity",
			            "confidence",
			            "scope",
			            "evidenceRefs"
			          ],
			          "properties": {
			            "findingId": {
			              "type": "string"
			            },
			            "title": {
			              "type": "string"
			            },
			            "summary": {
			              "type": "string"
			            },
			            "category": {
			              "type": "string"
			            },
			            "severity": {
			              "enum": [
			                "LOW",
			                "MEDIUM",
			                "HIGH",
			                "CRITICAL"
			              ],
			              "type": "string"
			            },
			            "confidence": {
			              "type": "number",
			              "minimum": 0,
			              "maximum": 1
			            },
			            "scope": {
			              "type": "array",
			              "items": {
			                "type": "string"
			              }
			            },
			            "evidenceRefs": {
			              "type": "array",
			              "items": {
			                "type": "object",
			                "additionalProperties": false,
			                "required": [
			                  "type",
			                  "ref",
			                  "label",
			                  "artifactType",
			                  "uri",
			                  "line",
			                  "contentHash"
			                ],
			                "properties": {
			                  "type": {
			                    "enum": [
			                      "ARTIFACT",
			                      "SOURCE_FILE"
			                    ],
			                    "description": "Use SOURCE_FILE for a current-workspace relative path, or ARTIFACT for a stable artifact name or URI from this execution.",
			                    "type": "string"
			                  },
			                  "ref": {
			                    "type": "string",
			                    "description": "SOURCE_FILE refs must be workspace-relative and must not be absolute or escape with '..'. ARTIFACT refs must be a real stable artifact name or URI produced by this execution, such as analysis-result.json, codex-events.jsonl, codex-result.txt, changes.patch, cached-changes.patch, git-diff-stat.txt, git-status-before.txt, git-status-after.txt, or untracked-files.txt."
			                  },
			                  "label": {
			                    "type": [
			                      "string",
			                      "null"
			                    ]
			                  },
			                  "artifactType": {
			                    "type": [
			                      "string",
			                      "null"
			                    ]
			                  },
			                  "uri": {
			                    "type": [
			                      "string",
			                      "null"
			                    ]
			                  },
			                  "line": {
			                    "type": [
			                      "integer",
			                      "null"
			                    ]
			                  },
			                  "contentHash": {
			                    "type": [
			                      "string",
			                      "null"
			                    ]
			                  }
			                }
			              }
			            }
			          }
			        }
			      },
			      "recommendations": {
			        "type": "array",
			        "items": {
			          "type": "object",
			          "additionalProperties": false,
			          "required": [
			            "localRecommendationId",
			            "findingIds",
			            "title",
			            "rationale",
			            "priority",
			            "risk",
			            "benefit",
			            "scope",
			            "dependencies",
			            "suggestedExecutionMode",
			            "approvalRequired",
			            "evidenceRefs",
			            "confidence",
			            "recommendedNextAction"
			          ],
			          "properties": {
			            "localRecommendationId": {
			              "type": "string",
			              "description": "Analysis-local identifier such as R-001. The server generates the global recommendationId."
			            },
			            "findingIds": {
			              "type": "array",
			              "items": {
			                "type": "string"
			              }
			            },
			            "title": {
			              "type": "string"
			            },
			            "rationale": {
			              "type": "string"
			            },
			            "priority": {
			              "enum": [
			                "LOW",
			                "MEDIUM",
			                "HIGH",
			                "CRITICAL"
			              ],
			              "type": "string"
			            },
			            "risk": {
			              "enum": [
			                "LOW",
			                "MEDIUM",
			                "HIGH",
			                "CRITICAL"
			              ],
			              "type": "string"
			            },
			            "benefit": {
			              "enum": [
			                "LOW",
			                "MEDIUM",
			                "HIGH",
			                "CRITICAL"
			              ],
			              "type": "string"
			            },
			            "scope": {
			              "type": "array",
			              "items": {
			                "type": "string"
			              }
			            },
			            "dependencies": {
			              "type": "array",
			              "items": {
			                "type": "string"
			              }
			            },
			            "suggestedExecutionMode": {
			              "enum": [
			                "READ_ONLY",
			                "READ_WRITE"
			              ],
			              "type": "string"
			            },
			            "approvalRequired": {
			              "type": "boolean"
			            },
			            "evidenceRefs": {
			              "type": "array",
			              "items": {
			                "type": "object",
			                "additionalProperties": false,
			                "required": [
			                  "type",
			                  "ref",
			                  "label",
			                  "artifactType",
			                  "uri",
			                  "line",
			                  "contentHash"
			                ],
			                "properties": {
			                  "type": {
			                    "enum": [
			                      "ARTIFACT",
			                      "SOURCE_FILE"
			                    ],
			                    "description": "Use SOURCE_FILE for a current-workspace relative path, or ARTIFACT for a stable artifact name or URI from this execution.",
			                    "type": "string"
			                  },
			                  "ref": {
			                    "type": "string",
			                    "description": "SOURCE_FILE refs must be workspace-relative and must not be absolute or escape with '..'. ARTIFACT refs must be a real stable artifact name or URI produced by this execution, such as analysis-result.json, codex-events.jsonl, codex-result.txt, changes.patch, cached-changes.patch, git-diff-stat.txt, git-status-before.txt, git-status-after.txt, or untracked-files.txt."
			                  },
			                  "label": {
			                    "type": [
			                      "string",
			                      "null"
			                    ]
			                  },
			                  "artifactType": {
			                    "type": [
			                      "string",
			                      "null"
			                    ]
			                  },
			                  "uri": {
			                    "type": [
			                      "string",
			                      "null"
			                    ]
			                  },
			                  "line": {
			                    "type": [
			                      "integer",
			                      "null"
			                    ]
			                  },
			                  "contentHash": {
			                    "type": [
			                      "string",
			                      "null"
			                    ]
			                  }
			                }
			              }
			            },
			            "confidence": {
			              "type": "number",
			              "minimum": 0,
			              "maximum": 1
			            },
			            "recommendedNextAction": {
			              "type": "object",
			              "additionalProperties": false,
			              "required": [
			                "actionId",
			                "title",
			                "description",
			                "goal",
			                "acceptanceCriteria",
			                "scope",
			                "dependencies",
			                "suggestedExecutionMode",
			                "approvalRequired",
			                "estimatedComplexity"
			              ],
			              "properties": {
			                "actionId": {
			                  "type": "string"
			                },
			                "title": {
			                  "type": "string"
			                },
			                "description": {
			                  "type": "string"
			                },
			                "goal": {
			                  "type": "string"
			                },
			                "acceptanceCriteria": {
			                  "type": "array",
			                  "items": {
			                    "type": "string"
			                  }
			                },
			                "scope": {
			                  "type": "array",
			                  "items": {
			                    "type": "string"
			                  }
			                },
			                "dependencies": {
			                  "type": "array",
			                  "items": {
			                    "type": "string"
			                  }
			                },
			                "suggestedExecutionMode": {
			                  "enum": [
			                    "READ_ONLY",
			                    "READ_WRITE"
			                  ],
			                  "type": "string"
			                },
			                "approvalRequired": {
			                  "type": "boolean"
			                },
			                "estimatedComplexity": {
			                  "enum": [
			                    "SMALL",
			                    "MEDIUM",
			                    "LARGE"
			                  ],
			                  "type": "string"
			                }
			              }
			            }
			          }
			        }
			      }
			    }
			  }
			""");
		initializeProposalSchema();
	}

	/**
	 * STRUCTURED-CODE-CHANGE-EXECUTOR-V1：CodeChangeProposal 输出 Schema。
	 * 模型只输出结构化修改建议，不调用任何写工具。DeepSeek 兼容约束：
	 * 无 $ref/$defs，enum 节点显式声明 type（沿用 a83684c/153f72f 教训）。
	 */
	private void initializeProposalSchema() throws IOException {
		proposalSchemaPath = Files.createTempFile("ai-dev-os-code-change-proposal-", ".json");
		Files.writeString(proposalSchemaPath, """
			{
			  "type": "object",
			  "additionalProperties": false,
			  "required": ["summary", "changes"],
			  "properties": {
			    "summary": {
			      "type": "string"
			    },
			    "changes": {
			      "type": "array",
			      "minItems": 1,
			      "items": {
			        "type": "object",
			        "additionalProperties": false,
			        "required": ["operation", "path", "oldText", "newText"],
			        "properties": {
			          "operation": {
			            "type": "string",
			            "enum": ["replace_text", "create_file"]
			          },
			          "path": {
			            "type": "string",
			            "description": "Workspace-relative file path; never absolute, never '..'"
			          },
			          "oldText": {
			            "type": "string",
			            "description": "replace_text: exact unique text to replace. create_file: empty string"
			          },
			          "newText": {
			            "type": "string",
			            "description": "UTF-8 text to write (empty string allowed)"
			          }
			        }
			      }
			    }
			  }
			}
			""");
	}

	public String path() {
		return path(false);
	}

	public String path(boolean projectAnalysis) {
		if (schemaPath == null) {
			throw new IllegalStateException("Codex output schema is not initialized");
		}
		return (projectAnalysis ? analysisSchemaPath : schemaPath).toString();
	}

	/** STRUCTURED-CODE-CHANGE-EXECUTOR-V1：CodeChangeProposal 输出 Schema 路径。 */
	public String proposalPath() {
		if (proposalSchemaPath == null) {
			throw new IllegalStateException("Codex proposal schema is not initialized");
		}
		return proposalSchemaPath.toString();
	}

	/**
	 * STRUCTURED-PROPOSAL-NO-TOOLS-EXECUTOR-V1：CodeChangeProposal Schema 文本。
	 * 无工具 StructuredGenerationExecutor 把同一 Schema 内嵌进 system prompt，
	 * 保证与 Codex CLI --output-schema 使用同一份定义，不维护第二套 schema。
	 */
	public String proposalSchemaText() {
		if (proposalSchemaPath == null) {
			throw new IllegalStateException("Codex proposal schema is not initialized");
		}
		try {
			return Files.readString(proposalSchemaPath);
		}
		catch (IOException exception) {
			throw new IllegalStateException("Failed to read proposal schema", exception);
		}
	}

	@PreDestroy
	void cleanup() throws IOException {
		if (schemaPath != null) {
			Files.deleteIfExists(schemaPath);
		}
		if (analysisSchemaPath != null) {
			Files.deleteIfExists(analysisSchemaPath);
		}
		if (proposalSchemaPath != null) {
			Files.deleteIfExists(proposalSchemaPath);
		}
	}
}
