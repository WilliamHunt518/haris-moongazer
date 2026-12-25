#include "Place.h"

#include "Components/InstancedStaticMeshComponent.h"
#include "Engine/StaticMesh.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "Misc/FileHelper.h"
#include "ProceduralMeshComponent.h"
#include "Serialization/MemoryReader.h"

namespace
{
	// As HARIS has it (tools/world/make_world.py, server/web/app/flight/sketch.js)
	constexpr double MetresPerDegree = 111320.0;

	template <typename T>
	void ReadRaw(FMemoryReader& In, TArray<T>& Out, uint32 Count)
	{
		if (In.IsError() || static_cast<int64>(Count) * static_cast<int64>(sizeof(T)) > In.TotalSize() - In.Tell())
		{
			In.SetError();
			return;
		}
		Out.SetNumUninitialized(static_cast<int32>(Count));
		In.Serialize(Out.GetData(), static_cast<int64>(Count) * static_cast<int64>(sizeof(T)));
	}
}

APlace::APlace()
{
	PrimaryActorTick.bCanEverTick = false;
	Mesh = CreateDefaultSubobject<UProceduralMeshComponent>(TEXT("Mesh"));
	Mesh->bUseAsyncCooking = true;
	Mesh->SetCustomDepthStencilValue(Ground);
	Mesh->SetCastShadow(false);
	RootComponent = Mesh;
}

UMaterialInterface* APlace::Coloured(const FLinearColor& Colour)
{
	// The engine's plain material, whose colour can be set. Real grass, tarmac and brick come later
	UMaterialInterface* Plain = LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial"));
	UMaterialInstanceDynamic* Material = UMaterialInstanceDynamic::Create(Plain, this);
	Material->SetVectorParameterValue(TEXT("Color"), Colour);
	return Material;
}

UMaterialInterface* APlace::Look(const FString& Name, const FLinearColor& Colour)
{
	const FString File = Name.Left(1).ToUpper() + Name.Mid(1);
	UMaterialInterface* Made = LoadObject<UMaterialInterface>(nullptr, *FString::Printf(TEXT("/Game/Look/%s.%s"), *File, *File), nullptr, LOAD_NoWarn);
	if (!Made)
	{
		return Coloured(Colour);
	}
	UMaterialInstanceDynamic* Material = UMaterialInstanceDynamic::Create(Made, this);
	CanBeWet.Add(Material);
	return Material;
}

void APlace::SetWet(float Wet)
{
	for (UMaterialInstanceDynamic* Material : CanBeWet)
	{
		Material->SetScalarParameterValue(TEXT("Wet"), Wet); // the water has no such setting, which does no harm
	}
}

void APlace::SetSun(const FVector& To)
{
	constexpr int32 Coarse = 4; // posts of the ground from one to the next
	const int32 Side = (Posts - 1) / Coarse + 1;
	if (Posts < 2 * Coarse)
	{
		return;
	}
	int32 Shaded = 0;
	const FVector2D Way = FVector2D(To.X, To.Y).GetSafeNormal() * Step * Coarse;
	const double Rise = To.Z / FMath::Max(0.001, FVector2D(To.X, To.Y).Size()) * Step * Coarse, Far = -Edge;
	for (int32 I = 0; I < Side; ++I)
	{
		for (int32 J = 0; J < Side; ++J)
		{
			FVector2D At(Edge + J * Coarse * Step, Edge + I * Coarse * Step);
			double Ray = GroundAt(At.X, At.Y) + 100;
			for (At += Way, Ray += Rise; FMath::Abs(At.X) <= Far && FMath::Abs(At.Y) <= Far && Ray < Highest; At += Way, Ray += Rise)
			{
				if (GroundAt(At.X, At.Y) > Ray)
				{
					++Shaded;
					break;
				}
			}
		}
	}
	const bool bShade = Shaded > Side * Side / 1000;
	UE_LOG(LogTemp, Display, TEXT("Hills shade %.1f%% of the place%s"), 100.0 * Shaded / (Side * Side), bShade ? TEXT("") : TEXT(": left out"));
	if (bShade && !Hills)
	{
		TArray<FVector> Points, Normals;
		TArray<int32> Corners;
		for (int32 I = 0; I < Side; ++I)
		{
			for (int32 J = 0; J < Side; ++J)
			{
				// Below all the ground around it, or it would shade that
				float Low = Highest;
				for (int32 R = FMath::Max(0, (I - 1) * Coarse); R <= FMath::Min(Posts - 1, (I + 1) * Coarse); ++R)
				{
					for (int32 C = FMath::Max(0, (J - 1) * Coarse); C <= FMath::Min(Posts - 1, (J + 1) * Coarse); ++C)
					{
						Low = FMath::Min(Low, Heights[R * Posts + C]);
					}
				}
				Points.Add(FVector(Edge + J * Coarse * Step, Edge + I * Coarse * Step, Low - 50));
				Normals.Add(FVector::UpVector);
				if (I + 1 < Side && J + 1 < Side)
				{
					const int32 K = I * Side + J;
					Corners.Append({ K, K + Side + 1, K + 1, K, K + Side, K + Side + 1 }); // as MakeFlat
				}
			}
		}
		Hills = NewObject<UProceduralMeshComponent>(this);
		Hills->SetRenderInMainPass(false);
		Hills->SetRenderCustomDepth(false);
		Hills->SetupAttachment(RootComponent);
		Hills->RegisterComponent();
		Hills->CreateMeshSection_LinearColor(0, Points, Corners, Normals, TArray<FVector2D>(), TArray<FLinearColor>(), TArray<FProcMeshTangent>(), false);
		Hills->SetMaterial(0, Coloured(FLinearColor::Black));
	}
	if (Hills)
	{
		Hills->SetCastShadow(bShade);
	}
}

UProceduralMeshComponent* APlace::Part(const FString& What)
{
	const TArray<FString> Names = { TEXT("ground"), TEXT("road"), TEXT("track"), TEXT("water"), TEXT("wall"), TEXT("roof") }; // as EKind
	const int32 Kind = Names.Find(What);
	if (Kind <= 0)
	{
		return Mesh;
	}
	TObjectPtr<UProceduralMeshComponent>& Component = Parts.FindOrAdd(What);
	if (!Component)
	{
		Component = NewObject<UProceduralMeshComponent>(this);
		Component->bUseAsyncCooking = true;
		Component->SetCustomDepthStencilValue(Kind + 1);
		Component->SetCastShadow(Kind + 1 >= Wall); // the rest lies flat on the ground, and is large: a lot of work for nothing
		Component->SetupAttachment(RootComponent);
		Component->RegisterComponent();
	}
	return Component;
}

UInstancedStaticMeshComponent* APlace::Instances(UStaticMesh* Shape, bool bBlocksView)
{
	UInstancedStaticMeshComponent* Component = NewObject<UInstancedStaticMeshComponent>(this);
	Component->SetStaticMesh(Shape);
	Component->SetCustomDepthStencilValue(Leaves);
	Component->SetCollisionEnabled(bBlocksView ? ECollisionEnabled::QueryOnly : ECollisionEnabled::NoCollision);
	Component->SetupAttachment(RootComponent);
	Component->RegisterComponent();
	return Component;
}

bool APlace::Load(const FString& File, FString& Why)
{
	TArray<uint8> Bytes;
	if (!FFileHelper::LoadFileToArray(Bytes, *File))
	{
		Why = FString::Printf(TEXT("No place at %s. Make one with tools/world/make_world.py"), *File);
		return false;
	}
	FMemoryReader In(Bytes);
	TArray<uint8> Magic;
	ReadRaw(In, Magic, 8);
	if (In.IsError() || FMemory::Memcmp(Magic.GetData(), "HARISWD2", 8) != 0)
	{
		Why = File + TEXT(" isn't a place, or is from another version of make_world.py");
		return false;
	}
	uint32 Side = 0;
	In << CentreLat << CentreLng << Side << Step << Edge;
	ReadRaw(In, Heights, Side * Side);
	Highest = Heights.IsEmpty() ? 0 : FMath::Max(Heights);

	struct FTree { float X, Y, Ground, Height, Crown; };
	uint32 TreeCount = 0;
	In << TreeCount;
	TArray<FTree> Trees;
	ReadRaw(In, Trees, TreeCount);

	// Where the ground is woodland: under the crowns, and between those that nearly touch. From 0 to 1 at each post
	TArray<float> Wood;
	Wood.SetNumZeroed(Heights.Num());
	for (const FTree& T : Trees)
	{
		const double Reach = (T.Crown + 450) / Step, C = (T.X - Edge) / Step, R = (T.Y - Edge) / Step;
		for (int32 I = FMath::Max(0, FMath::CeilToInt32(R - Reach)); I <= FMath::Min<int32>(Side - 1, FMath::FloorToInt32(R + Reach)); ++I)
		{
			for (int32 J = FMath::Max(0, FMath::CeilToInt32(C - Reach)); J <= FMath::Min<int32>(Side - 1, FMath::FloorToInt32(C + Reach)); ++J)
			{
				float& Here = Wood[I * Side + J];
				Here = FMath::Min(1.f, Here + 0.5f * static_cast<float>(1 - FMath::Square(FMath::Min(1.0, FVector2D(J - C, I - R).Size() / Reach))));
			}
		}
	}

	uint32 Sections = 0;
	In << Sections;
	for (uint32 S = 0; S < Sections && !In.IsError(); ++S)
	{
		uint32 NameLength = 0, PointCount = 0, CornerCount = 0;
		TArray<uint8> Name;
		FLinearColor Colour;
		In << NameLength;
		ReadRaw(In, Name, NameLength);
		In << Colour.R << Colour.G << Colour.B << PointCount << CornerCount;
		TArray<FVector3f> Points, Facing;
		TArray<FVector4f> Paint; // for the materials of the buildings
		TArray<int32> Corners;
		ReadRaw(In, Points, PointCount);
		ReadRaw(In, Facing, PointCount);
		ReadRaw(In, Paint, PointCount);
		ReadRaw(In, Corners, CornerCount);
		if (In.IsError())
		{
			break;
		}
		TArray<FVector> Vertices, Normals;
		Vertices.Reserve(Points.Num());
		Normals.Reserve(Points.Num());
		for (int32 I = 0; I < Points.Num(); ++I)
		{
			Vertices.Add(FVector(Points[I]));
			Normals.Add(FVector(Facing[I]));
		}
		const FString What(NameLength, reinterpret_cast<const ANSICHAR*>(Name.GetData()));
		// Only buildings can hide a target from the camera, apart from trees
		const bool bBuilding = What == TEXT("wall") || What == TEXT("roof");
		TArray<FLinearColor> Tints;
		TArray<FVector2D> Along;
		if (bBuilding)
		{
			for (const FVector4f& P : Paint)
			{
				Along.Add(FVector2D(P.X, P.Y));
				Tints.Add(FLinearColor(P.Z, P.W, 0));
			}
		}
		if (What == TEXT("ground"))
		{
			Tints.Reserve(Points.Num());
			for (const FVector3f& Point : Points)
			{
				const int32 J = FMath::Clamp(FMath::RoundToInt32((Point.X - Edge) / Step), 0, static_cast<int32>(Side) - 1);
				const int32 I = FMath::Clamp(FMath::RoundToInt32((Point.Y - Edge) / Step), 0, static_cast<int32>(Side) - 1);
				Tints.Add(FLinearColor(Wood[I * Side + J], 0, 0));
			}
		}
		UProceduralMeshComponent* On = Part(What);
		On->CreateMeshSection_LinearColor(static_cast<int32>(S), Vertices, Corners, Normals, Along, Tints, TArray<FProcMeshTangent>(), bBuilding, false);
		On->SetMaterial(static_cast<int32>(S), Look(What, Colour));
	}
	if (In.IsError() || Side < 2)
	{
		Why = File + TEXT(" is cut short. Make it again");
		Mesh->ClearAllMeshSections();
		for (const auto& [What, On] : Parts)
		{
			On->ClearAllMeshSections();
		}
		Heights.Empty();
		return false;
	}
	Posts = static_cast<int32>(Side);

	// The trees of Tools/make_look.py, stretched to the height and crown of each. Which one, and which way round, is by chance
	TArray<UStaticMesh*> Kinds;
	for (int32 Kind = 0; Kind < 4; ++Kind)
	{
		if (UStaticMesh* Made = LoadObject<UStaticMesh>(nullptr, *FString::Printf(TEXT("/Game/Look/Tree%d.Tree%d"), Kind, Kind), nullptr, LOAD_NoWarn))
		{
			Kinds.Add(Made);
		}
	}
	TArray<TArray<FTransform>> Leafy;
	Leafy.SetNum(Kinds.Num());
	FRandomStream Chance(1);
	// The engine's shapes are 100 cm across, with the middle at 0
	TArray<FTransform> Crowns, Trunks;
	for (const FTree& T : Trees)
	{
		if (!Kinds.IsEmpty())
		{
			const int32 Kind = Chance.RandHelper(Kinds.Num());
			Leafy[Kind].Add(FTransform(FRotator(0, Chance.FRandRange(0.f, 360.f), 0), FVector(T.X, T.Y, T.Ground), FVector(T.Crown / 350, T.Crown / 350, T.Height / 1500)));
		}
		Crowns.Add(FTransform(FRotator::ZeroRotator, FVector(T.X, T.Y, T.Ground + T.Height * 0.6), FVector(T.Crown / 50, T.Crown / 50, T.Height * 0.8 / 100)));
		Trunks.Add(FTransform(FRotator::ZeroRotator, FVector(T.X, T.Y, T.Ground + T.Height * 0.15), FVector(0.004 * T.Height / 20, 0.004 * T.Height / 20, T.Height * 0.4 / 100)));
	}
	// What a tree hides from the camera is what is drawn of it: each leaf can be hit
	for (int32 Kind = 0; Kind < Kinds.Num(); ++Kind)
	{
		Instances(Kinds[Kind], true)->AddInstances(Leafy[Kind], false);
	}
	if (Kinds.IsEmpty())
	{
		UInstancedStaticMeshComponent* Plain = Instances(LoadObject<UStaticMesh>(nullptr, TEXT("/Engine/BasicShapes/Sphere.Sphere")), true);
		Plain->SetMaterial(0, Coloured(FLinearColor(0.035f, 0.09f, 0.02f)));
		Plain->AddInstances(Crowns, false);
		UInstancedStaticMeshComponent* Stems = Instances(LoadObject<UStaticMesh>(nullptr, TEXT("/Engine/BasicShapes/Cylinder.Cylinder")), false);
		Stems->SetMaterial(0, Coloured(FLinearColor(0.08f, 0.05f, 0.03f)));
		Stems->AddInstances(Trunks, false);
	}
	return true;
}

void APlace::MakeFlat(double Lat, double Lng)
{
	CentreLat = Lat;
	CentreLng = Lng;
	const double Half = 200000;
	const TArray<FVector> Vertices = { FVector(-Half, -Half, 0), FVector(Half, -Half, 0), FVector(Half, Half, 0), FVector(-Half, Half, 0) };
	const TArray<FVector> Normals = { FVector::UpVector, FVector::UpVector, FVector::UpVector, FVector::UpVector };
	const TArray<int32> Corners = { 0, 2, 1, 0, 3, 2 };
	Mesh->CreateMeshSection_LinearColor(0, Vertices, Corners, Normals, TArray<FVector2D>(), TArray<FLinearColor>(), TArray<FProcMeshTangent>(), false);
	Mesh->SetMaterial(0, Look(TEXT("ground"), FLinearColor(0.09f, 0.17f, 0.05f)));
}

FVector APlace::Locate(double Lat, double Lng, double Height) const
{
	const double X = (Lng - CentreLng) * MetresPerDegree * FMath::Cos(FMath::DegreesToRadians(CentreLat)) * 100;
	const double Y = (CentreLat - Lat) * MetresPerDegree * 100;
	return FVector(X, Y, GroundAt(X, Y) + Height * 100);
}

void APlace::Whereabouts(const FVector& At, double& Lat, double& Lng, double& Height) const
{
	Lng = CentreLng + At.X / (MetresPerDegree * FMath::Cos(FMath::DegreesToRadians(CentreLat)) * 100);
	Lat = CentreLat - At.Y / (MetresPerDegree * 100);
	Height = (At.Z - GroundAt(At.X, At.Y)) / 100;
}

double APlace::GroundAt(double X, double Y) const
{
	if (Posts < 2)
	{
		return 0;
	}
	double C = FMath::Clamp((X - Edge) / Step, 0.0, Posts - 1.0), R = FMath::Clamp((Y - Edge) / Step, 0.0, Posts - 1.0);
	const int32 J = FMath::Min(static_cast<int32>(C), Posts - 2), I = FMath::Min(static_cast<int32>(R), Posts - 2);
	C -= J;
	R -= I;
	const double NW = Heights[I * Posts + J], NE = Heights[I * Posts + J + 1], SW = Heights[(I + 1) * Posts + J], SE = Heights[(I + 1) * Posts + J + 1];
	return C > R ? NW + (NE - NW) * C + (SE - NE) * R : NW + (SW - NW) * R + (SE - SW) * C;
}
