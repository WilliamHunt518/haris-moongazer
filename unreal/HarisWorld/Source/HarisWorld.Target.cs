using UnrealBuildTool;

public class HarisWorldTarget : TargetRules
{
	public HarisWorldTarget(TargetInfo Target) : base(Target)
	{
		Type = TargetType.Game;
		DefaultBuildSettings = BuildSettingsVersion.Latest;
		IncludeOrderVersion = EngineIncludeOrderVersion.Latest;
		ExtraModuleNames.Add("HarisWorld");
	}
}
