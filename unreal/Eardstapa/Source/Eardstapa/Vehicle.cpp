#include "Vehicle.h"

#include "Components/StaticMeshComponent.h"
#include "Engine/StaticMesh.h"
#include "Materials/MaterialInstanceDynamic.h"

namespace
{
	// To be where HARIS last had it this long after the news. Longer than the news takes to come, so it never stops to wait
	constexpr double Behind = 0.2; // seconds
}

AVehicle::AVehicle()
{
	PrimaryActorTick.bCanEverTick = true;
	RootComponent = CreateDefaultSubobject<USceneComponent>(TEXT("Root"));
}

void AVehicle::Part(const TCHAR* Shape, const FVector& At, const FVector& Metres, const FLinearColor& Colour)
{
	UStaticMeshComponent* Component = NewObject<UStaticMeshComponent>(this);
	Component->SetStaticMesh(LoadObject<UStaticMesh>(nullptr, Shape));
	UMaterialInstanceDynamic* Material = UMaterialInstanceDynamic::Create(LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial")), this);
	Material->SetVectorParameterValue(TEXT("Color"), Colour);
	Component->SetMaterial(0, Material);
	Component->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Component->SetupAttachment(RootComponent);
	Component->SetRelativeLocation(At * 100);
	Component->SetRelativeScale3D(Metres);
	Component->RegisterComponent();
}

void AVehicle::Shape(const FString& Kind)
{
	const TCHAR* Cube = TEXT("/Engine/BasicShapes/Cube.Cube");
	const TCHAR* Disc = TEXT("/Engine/BasicShapes/Cylinder.Cylinder");
	const FLinearColor Dark(0.02f, 0.02f, 0.025f);
	if (Kind == TEXT("air"))
	{
		// About the size of an M300, X being forwards
		Part(Cube, FVector::ZeroVector, FVector(0.45, 0.25, 0.18), FLinearColor(0.9f, 0.3f, 0.03f));
		Part(Cube, FVector(0.27, 0, 0), FVector(0.12, 0.2, 0.12), FLinearColor(0.9f, 0.9f, 0.9f)); // the front
		for (const double Side : { -1.0, 1.0 })
		{
			for (const double End : { -1.0, 1.0 })
			{
				Part(Cube, FVector(End * 0.2, Side * 0.2, 0.05), FVector(0.05, 0.05, 0.05), Dark);
				Part(Disc, FVector(End * 0.35, Side * 0.35, 0.1), FVector(0.5, 0.5, 0.01), Dark);
			}
		}
	}
	else
	{
		const bool bBoat = Kind == TEXT("water");
		Part(Cube, FVector(0, 0, 0.7), FVector(5, 2, 1), bBoat ? FLinearColor(0.8f, 0.1f, 0.05f) : FLinearColor(0.8f, 0.6f, 0.05f));
		Part(Cube, FVector(bBoat ? -0.5 : 1.2, 0, 1.6), FVector(1.8, 1.7, 0.8), FLinearColor(0.6f, 0.65f, 0.7f));
	}
}

void AVehicle::MoveTo(const FVector& Where, double Yaw)
{
	Goal = Where;
	GoalYaw = Yaw;
	// The first time, and after a jump such as a new mission, it doesn't fly across the place
	if (!bPlaced || FVector::Dist(Where, GetActorLocation()) > 20000)
	{
		SetActorLocationAndRotation(Where, FRotator(0, Yaw, 0));
		bPlaced = true;
	}
	Speed = FVector::Dist(Goal, GetActorLocation()) / Behind;
	Turning = FMath::Abs(FMath::FindDeltaAngleDegrees(GetActorRotation().Yaw, GoalYaw)) / Behind;
}

void AVehicle::Tick(float DeltaSeconds)
{
	Super::Tick(DeltaSeconds);
	// At an even speed: slowing down towards each new place would make it jerk ten times a second
	const double Yaw = GetActorRotation().Yaw, Left = FMath::FindDeltaAngleDegrees(Yaw, GoalYaw), Turn = Turning * DeltaSeconds;
	const double Step = Speed * DeltaSeconds;
	const FVector To = Goal - GetActorLocation();
	SetActorLocationAndRotation(To.Size() <= Step ? Goal : GetActorLocation() + To.GetSafeNormal() * Step, FRotator(0, Yaw + FMath::Clamp(Left, -Turn, Turn), 0));
}
