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

UInstancedStaticMeshComponent* APlace::Instances(const TCHAR* Shape, const FLinearColor& Colour, bool bBlocksView)
{
	UInstancedStaticMeshComponent* Component = NewObject<UInstancedStaticMeshComponent>(this);
	Component->SetStaticMesh(LoadObject<UStaticMesh>(nullptr, Shape));
	Component->SetMaterial(0, Coloured(Colour));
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
	if (In.IsError() || FMemory::Memcmp(Magic.GetData(), "HARISWD1", 8) != 0)
	{
		Why = File + TEXT(" isn't a place, or is from another version of make_world.py");
		return false;
	}
	uint32 Side = 0;
	In << CentreLat << CentreLng << Side << Step << Edge;
	ReadRaw(In, Heights, Side * Side);

	struct FTree { float X, Y, Ground, Height, Crown; };
	uint32 TreeCount = 0;
	In << TreeCount;
	TArray<FTree> Trees;
	ReadRaw(In, Trees, TreeCount);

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
		TArray<int32> Corners;
		ReadRaw(In, Points, PointCount);
		ReadRaw(In, Facing, PointCount);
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
		// Only buildings can hide a target from the camera, apart from trees
		const bool bBlocksView = NameLength == 4 && (FMemory::Memcmp(Name.GetData(), "wall", 4) == 0 || FMemory::Memcmp(Name.GetData(), "roof", 4) == 0);
		Mesh->CreateMeshSection_LinearColor(static_cast<int32>(S), Vertices, Corners, Normals, TArray<FVector2D>(), TArray<FLinearColor>(), TArray<FProcMeshTangent>(), bBlocksView);
		Mesh->SetMaterial(static_cast<int32>(S), Coloured(Colour));
	}
	if (In.IsError() || Side < 2)
	{
		Why = File + TEXT(" is cut short. Make it again");
		Mesh->ClearAllMeshSections();
		Heights.Empty();
		return false;
	}
	Posts = static_cast<int32>(Side);

	// The engine's shapes are 100 cm across, with the middle at 0
	TArray<FTransform> Crowns, Trunks;
	for (const FTree& T : Trees)
	{
		Crowns.Add(FTransform(FRotator::ZeroRotator, FVector(T.X, T.Y, T.Ground + T.Height * 0.6), FVector(T.Crown / 50, T.Crown / 50, T.Height * 0.8 / 100)));
		Trunks.Add(FTransform(FRotator::ZeroRotator, FVector(T.X, T.Y, T.Ground + T.Height * 0.15), FVector(0.004 * T.Height / 20, 0.004 * T.Height / 20, T.Height * 0.4 / 100)));
	}
	Instances(TEXT("/Engine/BasicShapes/Sphere.Sphere"), FLinearColor(0.035f, 0.09f, 0.02f), true)->AddInstances(Crowns, false);
	Instances(TEXT("/Engine/BasicShapes/Cylinder.Cylinder"), FLinearColor(0.08f, 0.05f, 0.03f), false)->AddInstances(Trunks, false);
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
	Mesh->SetMaterial(0, Coloured(FLinearColor(0.09f, 0.17f, 0.05f)));
}

FVector APlace::Locate(double Lat, double Lng, double Height) const
{
	const double X = (Lng - CentreLng) * MetresPerDegree * FMath::Cos(FMath::DegreesToRadians(CentreLat)) * 100;
	const double Y = (CentreLat - Lat) * MetresPerDegree * 100;
	return FVector(X, Y, GroundAt(X, Y) + Height * 100);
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
