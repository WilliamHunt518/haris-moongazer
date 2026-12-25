using UnrealBuildTool;

public class Eardstapa : ModuleRules
{
	public Eardstapa(ReadOnlyTargetRules Target) : base(Target)
	{
		PCHUsage = PCHUsageMode.UseExplicitOrSharedPCHs;
		PublicDependencyModuleNames.AddRange(new string[] { "Core", "CoreUObject", "Engine", "ProceduralMeshComponent" });
		PrivateDependencyModuleNames.AddRange(new string[] { "HTTP", "ImageCore", "ImageWrapper", "Json", "RenderCore", "RHI" });
	}
}
