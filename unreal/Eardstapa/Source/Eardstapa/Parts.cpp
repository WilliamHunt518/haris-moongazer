#include "Parts.h"

#include "Components/StaticMeshComponent.h"
#include "Engine/StaticMesh.h"
#include "GameFramework/Actor.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "ProceduralMeshComponent.h"

namespace Parts
{
const TCHAR* const Cube = TEXT("/Engine/BasicShapes/Cube.Cube");
const TCHAR* const Ball = TEXT("/Engine/BasicShapes/Sphere.Sphere");
const TCHAR* const Drum = TEXT("/Engine/BasicShapes/Cylinder.Cylinder");

UStaticMeshComponent* Add(USceneComponent* Under, int32 Kind, const TCHAR* Shape, const FVector& At, const FVector& Metres, const FLinearColor& Colour, const FRotator& Turn)
{
	UStaticMeshComponent* Component = NewObject<UStaticMeshComponent>(Under->GetOwner());
	Component->SetStaticMesh(LoadObject<UStaticMesh>(nullptr, Shape));
	UMaterialInstanceDynamic* Material = UMaterialInstanceDynamic::Create(LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial")), Component);
	Material->SetVectorParameterValue(TEXT("Color"), Colour);
	Component->SetMaterial(0, Material);
	Component->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Component->SetCustomDepthStencilValue(Kind);
	Component->SetupAttachment(Under);
	Component->SetRelativeLocationAndRotation(At * 100, Turn);
	Component->SetRelativeScale3D(Metres);
	Component->RegisterComponent();
	return Component;
}

UStaticMeshComponent* Rod(USceneComponent* Under, int32 Kind, const FVector& From, const FVector& To, double Thick, const FLinearColor& Colour)
{
	return Add(Under, Kind, Drum, (From + To) / 2, FVector(Thick, Thick, FVector::Dist(From, To)), Colour, FRotationMatrix::MakeFromZ(To - From).Rotator());
}

UProceduralMeshComponent* Prism(USceneComponent* Under, int32 Kind, const TArray<FVector2D>& Outline, double Low, double High, const FLinearColor& Colour, const FVector& Middle)
{
	double Down = Outline[0].Y, Up = Down;
	for (const FVector2D& P : Outline)
	{
		Down = FMath::Min(Down, P.Y);
		Up = FMath::Max(Up, P.Y);
	}
	TArray<FVector> Ends[2]; // left and right
	FVector Core = FVector::ZeroVector;
	for (const FVector2D& P : Outline)
	{
		const double Half = FMath::Lerp(Low, High, (P.Y - Down) / FMath::Max(1e-6, Up - Down));
		Ends[0].Add((FVector(P.X, -Half, P.Y) - Middle) * 100);
		Ends[1].Add((FVector(P.X, Half, P.Y) - Middle) * 100);
		Core += (Ends[0].Last() + Ends[1].Last()) / (2 * Outline.Num());
	}
	TArray<FVector> Vertices, Normals;
	TArray<int32> Corners;
	const auto Face = [&](const TArray<FVector>& Points)
	{
		FVector Normal = ((Points[1] - Points[0]) ^ (Points[2] - Points[0])).GetSafeNormal();
		const bool bOut = (Normal | (Points[0] - Core)) > 0;
		const int32 First = Vertices.Num();
		for (const FVector& Point : Points)
		{
			Vertices.Add(Point);
			Normals.Add(bOut ? Normal : -Normal);
		}
		for (int32 I = 2; I < Points.Num(); ++I)
		{
			Corners.Append({ First, First + (bOut ? I : I - 1), First + (bOut ? I - 1 : I) }); // clockwise from outside
		}
	};
	Face(Ends[0]);
	Face(Ends[1]);
	for (int32 I = 0; I < Outline.Num(); ++I)
	{
		const int32 J = (I + 1) % Outline.Num();
		Face({ Ends[0][I], Ends[0][J], Ends[1][J], Ends[1][I] });
	}
	UProceduralMeshComponent* Mesh = NewObject<UProceduralMeshComponent>(Under->GetOwner());
	Mesh->SetupAttachment(Under);
	Mesh->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Mesh->SetCustomDepthStencilValue(Kind);
	Mesh->RegisterComponent();
	Mesh->CreateMeshSection_LinearColor(0, Vertices, Corners, Normals, TArray<FVector2D>(), TArray<FLinearColor>(), TArray<FProcMeshTangent>(), false);
	UMaterialInstanceDynamic* Paint = UMaterialInstanceDynamic::Create(LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial")), Mesh);
	Paint->SetVectorParameterValue(TEXT("Color"), Colour);
	Mesh->SetMaterial(0, Paint);
	return Mesh;
}

void Glow(UStaticMeshComponent* On, const TCHAR* Material, const FLinearColor& Colour)
{
	On->SetCastShadow(false);
	if (UMaterialInterface* Made = LoadObject<UMaterialInterface>(nullptr, *FString::Printf(TEXT("/Game/Look/%s.%s"), Material, Material), nullptr, LOAD_NoWarn))
	{
		UMaterialInstanceDynamic* Mine = UMaterialInstanceDynamic::Create(Made, On);
		Mine->SetVectorParameterValue(TEXT("Color"), Colour);
		On->SetMaterial(0, Mine);
	}
}

void DimRotors(const AActor& Of, double Dark)
{
	Of.ForEachComponent<UStaticMeshComponent>(false, [Dark](UStaticMeshComponent* Part)
	{
		UMaterialInstanceDynamic* Mine = Cast<UMaterialInstanceDynamic>(Part->GetMaterial(0));
		if (Mine && Mine->Parent && Mine->Parent->GetFName() == TEXT("Rotor"))
		{
			Mine->SetVectorParameterValue(TEXT("Color"), FLinearColor(0.018f, 0.018f, 0.02f) * static_cast<float>(FMath::Lerp(1.0, 0.06, Dark)));
		}
	});
}
}
