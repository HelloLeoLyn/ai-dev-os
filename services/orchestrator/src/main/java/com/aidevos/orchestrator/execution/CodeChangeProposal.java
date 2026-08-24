package com.aidevos.orchestrator.execution;

import java.util.List;

/**
 * STRUCTURED-CODE-CHANGE-EXECUTOR-V1：模型产出的结构化修改建议。
 *
 * 模型不再负责调用写工具，只输出 CodeChangeProposal；真正的文件写入由
 * Orchestrator 的确定性 patch.apply 工具完成。V1 只支持 replace_text 与
 * create_file；禁止删除、重命名、二进制修改及任何 Shell 命令。
 *
 * @param summary 修改摘要，非空
 * @param changes 修改列表，非空且数量/总大小受限
 */
public record CodeChangeProposal(String summary, List<Change> changes) {

	public static final String OP_REPLACE_TEXT = "replace_text";
	public static final String OP_CREATE_FILE = "create_file";

	public CodeChangeProposal {
		changes = changes == null ? List.of() : List.copyOf(changes);
	}

	/**
	 * 单条修改。oldText 语义：
	 * <ul>
	 *   <li>replace_text：必须非空，且必须在目标文件中存在且唯一；</li>
	 *   <li>create_file：必须为空字符串（目标文件不得已存在）。</li>
	 * </ul>
	 * newText 为要写入的 UTF-8 文本（允许为空字符串）。
	 */
	public record Change(String operation, String path, String oldText, String newText) {
	}
}
