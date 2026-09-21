package com.tico.mineagent.agent;

public record AgentToolMetadata(
		String title,
		String category,
		String status,
		boolean readOnly,
		boolean destructive,
		boolean countedOperation,
		boolean captureTool,
		boolean setupTool,
		boolean sandboxRequired,
		boolean worldChanging) {
	public boolean queryTool() {
		return readOnly && !captureTool;
	}

	public static AgentToolMetadata forName(String name, boolean fallbackReadOnly) {
		return switch (name) {
			case "mineagent_get_sandbox" -> metadata("Get Sandbox", "Context", true, false, false, false, false, false, false);
			case AgentHostToolRegistry.UPDATE_PLAN_TOOL -> metadata("Update Plan", "Host State", false, false, false, false, false, false, false);
			case "mineagent_block_palette_query" -> metadata("Block Palette Query", "Palette", true, false, false, false, false, false, false);
			case MineAgentToolRegistry.BLOCK_FIND_TOOL -> metadata("Find Blocks", "Block Query", true, false, false, false, false, false, false);
			case MineAgentToolRegistry.BLOCK_DEBUG_3X3_TOOL -> metadata("Debug 3x3 Blocks", "Block Query", true, false, false, false, false, false, false);
			case MineAgentToolRegistry.CLIENT_RAYCAST_TOOL -> metadata("Raycast Capture", "Perception", true, false, false, true, false, true, false);
			case MineAgentToolRegistry.CLIENT_VIRTUAL_CAMERA_TOOL -> metadata("Virtual Camera Capture", "Perception", true, false, false, true, false, false, false);
			case MineAgentToolRegistry.CLIENT_DEPTH_TOOL -> metadata("GPU Depth Capture", "Perception", true, false, false, true, false, false, false);
            case MineAgentToolRegistry.CLIENT_SECTION_TOOL -> metadata("Architectural Section Capture", "Perception", true, false, false, true, false, false, false);
			case MineAgentToolRegistry.CLIENT_ORTHOGRAPHIC_TOOL -> metadata("Orthographic / Axonometric Capture", "Perception", true, false, false, true, false, false, false);
			case "mineagent_mask_define" -> metadata("Define Mask", "Setup", false, false, false, false, true, false, false);
			case "mineagent_mask_list" -> metadata("List Masks", "Context", true, false, false, false, false, false, false);
			case "mineagent_mask_delete" -> metadata("Delete Mask", "Setup", false, false, false, false, true, false, false);
			case "mineagent_set_anchor" -> metadata("Set Anchor", "Setup", false, false, false, false, true, true, false);
			case "mineagent_prototype_sandbox_create" -> metadata("Create Prototype Sandbox", "Setup", false, false, false, false, true, true, false);
			case "mineagent_prototype_sandbox_clear" -> metadata("Clear Prototype Sandbox", "Setup", false, false, false, false, true, false, false);
			case "mineagent_project_list" -> metadata("List Projects", "Project", true, false, false, false, false, false, false);
			case "mineagent_project_select" -> metadata("Select Project", "Project", false, false, false, false, true, false, false);
			case "mineagent_structure_define" -> metadata("Define Structure Component", "Structure Trace", false, false, false, false, true, true, false);
			case "mineagent_structure_list" -> metadata("List Structure Components", "Structure Trace", true, false, false, false, false, false, false);
			case MineAgentToolRegistry.STRUCTURE_COMPARE_BBOXES_TOOL -> metadata("Compare Structure Bboxes", "Structure Trace", true, false, false, false, false, true, false);
			case "mineagent_structure_sequence_optimize" -> metadata("Optimize Structure Sequence", "Structure Trace", true, false, false, false, false, false, false);
			case "mineagent_design_doc_write" -> metadata("Write Design Doc", "Design Docs", false, false, false, false, true, false, false);
			case "mineagent_design_doc_read" -> metadata("Read Design Doc", "Design Docs", true, false, false, false, false, false, false);
			case "mineagent_design_image_delete" -> metadata("Delete Design Image", "Design Docs", false, true, false, false, true, false, false);
			case "mineagent_set_block" -> edit("Set Block");
			case com.tico.mineagent.agent.python.PythonTools.EXECUTE -> edit("Execute Python Modelling");
			case com.tico.mineagent.agent.python.PythonTools.SNAPSHOT -> metadata("Python World Snapshot", "Block Query", true, false, false, false, false, true, false);
			case "mineagent_line" -> edit("Line");
			case "mineagent_curve" -> edit("Curve");
			case "mineagent_shape_generate" -> edit("Generate Shape");
			case "mineagent_surface_generate" -> edit("Generate Control-point Surface");
			case "mineagent_mesh_fit" -> edit("Generate Mesh / OBJ");
			case "mineagent_replace" -> edit("Replace");
			case "mineagent_move" -> edit("Move");
			case "mineagent_copy" -> metadata("Copy", "Clipboard/Transform", false, false, true, false, false, true, false);
			case "mineagent_paste" -> metadata("Paste", "Clipboard/Transform", false, true, true, false, false, true, true);
			case "mineagent_stack" -> metadata("Stack", "Clipboard/Transform", false, true, true, false, false, true, true);
			case "mineagent_rotate" -> metadata("Rotate", "Clipboard/Transform", false, true, true, false, false, true, true);
			case "mineagent_flip" -> metadata("Flip", "Clipboard/Transform", false, true, true, false, false, true, true);
			case "mineagent_undo" -> metadata("Undo", "History", false, true, true, false, false, true, true);
			case "mineagent_redo" -> metadata("Redo", "History", false, true, true, false, false, true, true);
			default -> metadata(name, "Uncategorized", fallbackReadOnly, false, false, false, false, false, false);
		};
	}

	public static AgentToolMetadata forName(String name) {
		return forName(name, false);
	}

	private static AgentToolMetadata edit(String title) {
		return metadata(title, "Geometry Edit", false, true, true, false, false, true, true);
	}

	private static AgentToolMetadata metadata(
			String title,
			String category,
			boolean readOnly,
			boolean destructive,
			boolean countedOperation,
			boolean captureTool,
			boolean setupTool,
			boolean sandboxRequired,
			boolean worldChanging) {
		return new AgentToolMetadata(
				title,
				category,
				"stable",
				readOnly,
				destructive,
				countedOperation,
				captureTool,
				setupTool,
				sandboxRequired,
				worldChanging);
	}
}
