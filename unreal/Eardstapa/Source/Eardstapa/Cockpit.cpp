#include "Cockpit.h"

#include "Components/StaticMeshComponent.h"
#include "Driven.h"
#include "EngineUtils.h"
#include "Parts.h"
#include "Place.h"
#include "Vehicle.h"

ACockpit::ACockpit()
{
	PrimaryActorTick.bCanEverTick = true;
	RootComponent = CreateDefaultSubobject<USceneComponent>(TEXT("Eye"));
}

bool ACockpit::Suits(const AVehicle& Vehicle) const
{
	return Vehicle.Kind() == What && Vehicle.IsCrewed() == bCrewed;
}

void ACockpit::Fit(const AVehicle& Of, bool bForWindow)
{
	const FAttitude::EKind Kind = Of.Kind();
	bCrewed = Of.IsCrewed();
	using namespace Parts;
	What = Kind;
	const FLinearColor Frame(0.018f, 0.02f, 0.023f), Matt(0.012f, 0.012f, 0.013f);
	const FLinearColor Paint = Kind == FAttitude::Air ? FLinearColor(0.9f, 0.3f, 0.03f) : Kind == FAttitude::Water ? FLinearColor(0.8f, 0.1f, 0.05f) : FLinearColor(0.8f, 0.55f, 0.04f);
	const int32 Warm = APlace::Roof; // for the thermal camera
	if (Kind == FAttitude::Helicopter)
	{
		Helicopter::Inside(RootComponent, Rotors);
		Instruments.Build(RootComponent, FVector(1.93, 0.24, 0.06) - Helicopter::Eye, true, 30);
	}
	else if (bCrewed)
	{
		Driven::Inside(RootComponent, Kind, Wheel);
		Instruments.Build(RootComponent, Driven::Panel(Kind), false, 15);
	}
	else
	{
		Add(RootComponent, Warm, Ball, FVector(0.8, 0, -0.66), FVector(0.95, 1.9, 0.5), Matt);    // the coaming
		Add(RootComponent, Warm, Ball, FVector(2.1, 0, -1.12), FVector(2.4, 0.95, 0.72), Paint);  // the nose
		for (const double Side : { -1.0, 1.0 })
		{
			const FVector Foot(0.68, Side * 0.62, -0.42), Bend(0.62, Side * 0.5, 0.18), Top(0.6, Side * 0.36, 0.325);
			Rod(RootComponent, Warm, Foot, Bend, 0.035, Frame);
			Rod(RootComponent, Warm, Bend, Top, 0.035, Frame);
			Add(RootComponent, Warm, Ball, Bend, FVector(0.035), Frame);
			Add(RootComponent, Warm, Ball, Top, FVector(0.035), Frame);
			if (Kind == FAttitude::Air)
			{
				const FVector Tip(2.15, Side * 1.75, -0.62);
				Rod(RootComponent, Warm, FVector(1.5, Side * 0.35, -1.05), Tip, 0.09, FLinearColor(0.12f, 0.12f, 0.13f));
				Rod(RootComponent, Warm, Tip - FVector(0, 0, 0.1), Tip + FVector(0, 0, 0.12), 0.16, Frame);
				Blades.Add(Add(RootComponent, Warm, Cube, Tip + FVector(0, 0, 0.14), FVector(1.7, 0.09, 0.02), Frame));
				Glow(Add(RootComponent, 0, Drum, Tip + FVector(0, 0, 0.14), FVector(1.75, 1.75, 0.006), Frame), TEXT("Rotor"), FLinearColor(0.015f, 0.015f, 0.018f));
				Glow(Add(RootComponent, Warm, Ball, Tip + FVector(0.1, 0, -0.02), FVector(0.05), FLinearColor::White), TEXT("Lamp"), Side < 0 ? FLinearColor(5, 0.1f, 0.05f) : FLinearColor(0.1f, 5, 0.7f));
			}
		}
		Rod(RootComponent, Warm, FVector(0.6, -0.36, 0.325), FVector(0.6, 0.36, 0.325), 0.035, Frame);
	}
	ForEachComponent<UPrimitiveComponent>(false, [bForWindow](UPrimitiveComponent* Part)
	{
		Part->SetCastShadow(false); // none on the world outside
		Part->SetRenderCustomDepth(Part->CustomDepthStencilValue > 0);
		Part->SetHiddenInSceneCapture(bForWindow);
		Part->SetVisibleInSceneCaptureOnly(!bForWindow);
	});
}

void ACockpit::Show(const AVehicle& Own, const TMap<FString, TObjectPtr<AVehicle>>& All, const APlace& Place, double Dark)
{
	if (Dark != Dimmed)
	{
		Dimmed = Dark;
		Parts::DimRotors(*this, Dark);
	}
	if (bCrewed)
	{
		Instruments.Show(Own, All, Place, Dark);
	}
	if (Wheel)
	{
		// Far more than the vehicle turns, as in a real one, and not at once
		Steered = FMath::Lerp(Steered, FMath::Clamp(3 * Own.Swinging(), -150.0, 150.0), 1 - FMath::Exp(-GetWorld()->GetDeltaSeconds() / 0.2));
		Wheel->SetRelativeRotation(FRotator(0, Steered, 0));
	}
}

void ACockpit::HideAll(UWorld* World, TArray<TObjectPtr<AActor>>& Hidden, const ACockpit* But)
{
	for (TActorIterator<ACockpit> It(World); It; ++It)
	{
		if (*It != But)
		{
			Hidden.Add(*It);
		}
	}
}

void ACockpit::Tick(float DeltaSeconds)
{
	Super::Tick(DeltaSeconds);
	for (int32 I = 0; I < Rotors.Parts.Num(); ++I)
	{
		Rotors.Parts[I]->AddLocalRotation(FRotator(0, -1045 * Rotors.Fast[I] * DeltaSeconds, 0));
	}
	for (int32 I = 0; I < Blades.Num(); ++I)
	{
		Blades[I]->AddRelativeRotation(FRotator(0, (I ? -1700 : 1700) * DeltaSeconds, 0));
	}
}
