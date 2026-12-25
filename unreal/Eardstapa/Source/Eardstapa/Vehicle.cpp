#include "Vehicle.h"

#include "Components/StaticMeshComponent.h"
#include "Engine/StaticMesh.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "Place.h"

namespace
{
	// To be where HARIS last had it this long after the news. Longer than the news takes to come, so it never stops to wait
	constexpr double Behind = 0.2; // seconds
	constexpr double Spin = 1900;  // of the rotors, in degrees a second: slower than real ones, which would only flicker

	const TCHAR* Cube = TEXT("/Engine/BasicShapes/Cube.Cube");
	const TCHAR* Ball = TEXT("/Engine/BasicShapes/Sphere.Sphere");
	const TCHAR* Drum = TEXT("/Engine/BasicShapes/Cylinder.Cylinder");
	const FLinearColor Dark(0.02f, 0.02f, 0.025f);
	const FLinearColor Glass(0.03f, 0.045f, 0.06f);
}

AVehicle::AVehicle()
{
	PrimaryActorTick.bCanEverTick = true;
	RootComponent = CreateDefaultSubobject<USceneComponent>(TEXT("Root"));
}

UStaticMeshComponent* AVehicle::Part(const TCHAR* Shape, const FVector& At, const FVector& Metres, const FLinearColor& Colour, const FRotator& Turn)
{
	UStaticMeshComponent* Component = NewObject<UStaticMeshComponent>(this);
	Component->SetStaticMesh(LoadObject<UStaticMesh>(nullptr, Shape));
	UMaterialInstanceDynamic* Material = UMaterialInstanceDynamic::Create(LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial")), this);
	Material->SetVectorParameterValue(TEXT("Color"), Colour);
	Component->SetMaterial(0, Material);
	Component->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Component->SetCustomDepthStencilValue(APlace::Vehicle);
	Component->SetupAttachment(RootComponent);
	Component->SetRelativeLocationAndRotation(At * 100, Turn);
	Component->SetRelativeScale3D(Metres);
	Component->RegisterComponent();
	return Component;
}

UStaticMeshComponent* AVehicle::Rod(const FVector& From, const FVector& To, double Thick, const FLinearColor& Colour)
{
	return Part(Drum, (From + To) / 2, FVector(Thick, Thick, FVector::Dist(From, To)), Colour, FRotationMatrix::MakeFromZ(To - From).Rotator());
}

void AVehicle::Glow(UStaticMeshComponent* On, const TCHAR* Material, const FLinearColor& Colour)
{
	On->SetCastShadow(false);
	if (UMaterialInterface* Made = LoadObject<UMaterialInterface>(nullptr, *FString::Printf(TEXT("/Game/Look/%s.%s"), Material, Material), nullptr, LOAD_NoWarn))
	{
		UMaterialInstanceDynamic* Mine = UMaterialInstanceDynamic::Create(Made, this);
		Mine->SetVectorParameterValue(TEXT("Color"), Colour);
		On->SetMaterial(0, Mine);
	}
}

void AVehicle::Shape(const FString& Kind)
{
	if (Kind == TEXT("air"))
	{
		// About the size of an M300
		const FLinearColor Orange(0.9f, 0.3f, 0.03f), Grey(0.12f, 0.12f, 0.13f);
		Part(Cube, FVector(0, 0, 0), FVector(0.42, 0.2, 0.12), Orange);
		Part(Ball, FVector(0, 0, 0.05), FVector(0.46, 0.23, 0.16), Orange);
		Part(Cube, FVector(-0.05, 0, -0.08), FVector(0.24, 0.16, 0.06), Dark); // the battery
		Rod(FVector(0.17, 0, -0.06), FVector(0.17, 0, -0.13), 0.04, Dark);
		Part(Ball, FVector(0.17, 0, -0.16), FVector(0.1), Dark);              // the camera
		Glow(Part(Ball, FVector(0.23, 0, 0.02), FVector(0.06), FLinearColor::White), TEXT("Lamp"), FLinearColor(4, 4, 4));
		for (const double Side : { -1.0, 1.0 })
		{
			for (const double End : { -1.0, 1.0 })
			{
				const FVector Tip(End * 0.32, Side * 0.32, 0.04);
				Rod(FVector(End * 0.13, Side * 0.08, 0.02), Tip, 0.035, Grey);
				Rod(Tip - FVector(0, 0, 0.03), Tip + FVector(0, 0, 0.06), 0.07, Dark);
				UStaticMeshComponent* Blade = Part(Cube, Tip + FVector(0, 0, 0.07), FVector(0.53, 0.045, 0.008), Dark, FRotator(0, 40 * End, 0));
				Blade->SetCastShadow(false);
				Glow(Part(Drum, Tip + FVector(0, 0, 0.07), FVector(0.55, 0.55, 0.004), Dark), TEXT("Rotor"), FLinearColor(0.015f, 0.015f, 0.018f)); // and their blur
				Blades.Insert(Blade, End == Side ? 0 : Blades.Num()); // those across from each other turn the same way
			}
			// What it stands on
			Rod(FVector(0, Side * 0.09, -0.05), FVector(0, Side * 0.17, -0.27), 0.02, Grey);
			Rod(FVector(-0.18, Side * 0.17, -0.27), FVector(0.18, Side * 0.17, -0.27), 0.02, Grey);
		}
	}
	else if (Kind == TEXT("water"))
	{
		const FLinearColor Red(0.8f, 0.1f, 0.05f), White(0.75f, 0.77f, 0.78f);
		Part(Cube, FVector(-0.65, 0, 0.35), FVector(3.7, 1.9, 0.8), Red);
		Part(Cube, FVector(1.2, 0, 0.35), FVector(1.9 / UE_SQRT_2, 1.9 / UE_SQRT_2, 0.8), Red, FRotator(0, 45, 0)); // half of it is the bow
		Part(Cube, FVector(-0.65, 0, 0.77), FVector(3.5, 1.6, 0.06), White);
		Part(Cube, FVector(-0.5, 0, 1.3), FVector(1.5, 1.3, 1), White);
		Part(Cube, FVector(-0.4, 0, 1.5), FVector(1.36, 1.34, 0.32), Glass);
		Rod(FVector(-0.9, 0, 1.8), FVector(-0.9, 0, 2.9), 0.06, White);
		Glow(Part(Ball, FVector(-0.9, 0, 2.95), FVector(0.14), FLinearColor::White), TEXT("Lamp"), FLinearColor(4, 4, 4));
		Part(Cube, FVector(-2.55, 0, 0.75), FVector(0.35, 0.4, 0.7), Dark); // the motor
	}
	else
	{
		const FLinearColor Yellow(0.8f, 0.55f, 0.04f);
		Part(Cube, FVector(0, 0, 0.62), FVector(5, 1.7, 0.25), Dark);
		Part(Cube, FVector(1.7, 0, 1.4), FVector(1.4, 1.95, 1.35), Yellow);
		Part(Cube, FVector(1.75, 0, 1.68), FVector(1.36, 2, 0.5), Glass);
		Part(Cube, FVector(-0.85, 0, 1.55), FVector(3.4, 2.05, 1.7), FLinearColor(0.62f, 0.63f, 0.62f));
		for (const double Side : { -1.0, 1.0 })
		{
			for (const double X : { 1.65, -0.75, -1.75 })
			{
				Rod(FVector(X, Side * 0.72, 0.45), FVector(X, Side * 1.02, 0.45), 0.9, Dark);
				Rod(FVector(X, Side * 1, 0.45), FVector(X, Side * 1.04, 0.45), 0.4, FLinearColor(0.4f, 0.4f, 0.4f));
			}
			Glow(Part(Ball, FVector(2.4, Side * 0.7, 0.95), FVector(0.18), FLinearColor::White), TEXT("Lamp"), FLinearColor(4, 3.8f, 3.2f));
		}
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
	for (int32 I = 0; I < Blades.Num(); ++I)
	{
		Blades[I]->AddRelativeRotation(FRotator(0, (I < 2 ? Spin : -Spin) * DeltaSeconds, 0));
	}
}
