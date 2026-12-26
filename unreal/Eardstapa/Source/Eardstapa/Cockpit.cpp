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
	return Vehicle.Kind() == What && Vehicle.IsCrewed();
}

void ACockpit::Fit(const AVehicle& Of, bool bForWindow)
{
	const FAttitude::EKind Kind = Of.Kind();
	What = Kind;
	if (Kind == FAttitude::Helicopter)
	{
		Helicopter::Inside(RootComponent, Rotors);
		Instruments.Build(RootComponent, FVector(1.93, 0.24, 0.06) - Helicopter::Eye, true, 30);
	}
	else if (Kind == FAttitude::Jet)
	{
		Jet::Inside(RootComponent);
		HeadUp.Build(RootComponent);
		Instruments.Build(RootComponent, Jet::Panel, true, 180, 200);
	}
	else
	{
		Driven::Inside(RootComponent, Kind, Wheel);
		Instruments.Build(RootComponent, Driven::Panel(Kind), false, 15);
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
	Instruments.Show(Own, All, Place, Dark);
	HeadUp.Show(Own, Place, *this, Dark);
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
}
