using UnrealBuildTool;

public class EardstapaTarget : TargetRules
{
	public EardstapaTarget(TargetInfo Target) : base(Target)
	{
		Type = TargetType.Game;
		DefaultBuildSettings = BuildSettingsVersion.Latest;
		IncludeOrderVersion = EngineIncludeOrderVersion.Latest;
		ExtraModuleNames.Add("Eardstapa");
	}
}
