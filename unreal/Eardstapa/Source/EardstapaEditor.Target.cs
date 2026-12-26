using UnrealBuildTool;

public class EardstapaEditorTarget : TargetRules
{
	public EardstapaEditorTarget(TargetInfo Target) : base(Target)
	{
		Type = TargetType.Editor;
		DefaultBuildSettings = BuildSettingsVersion.Latest;
		IncludeOrderVersion = EngineIncludeOrderVersion.Latest;
		ExtraModuleNames.Add("Eardstapa");
	}
}
