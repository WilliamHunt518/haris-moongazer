#include "Parts.h"

#include "Components/StaticMeshComponent.h"
#include "Engine/StaticMesh.h"
#include "GameFramework/Actor.h"
#include "Materials/MaterialInstanceDynamic.h"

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
