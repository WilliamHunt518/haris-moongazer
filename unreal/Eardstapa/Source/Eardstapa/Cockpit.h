#pragma once

#include "Attitude.h"
#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Helicopter.h"
#include "Jet.h"
#include "Cockpit.generated.h"

/** What the pilot of a helicopter, or the driver of a boat or a truck, sees of the own vehicle: the frames, the instruments and
    the controls. Its middle is the pilot's eye. A drone has none: its first-person camera sees the drone itself, at the edge. */
UCLASS()
class ACockpit : public AActor
{
	GENERATED_BODY()

public:
	ACockpit();
	virtual void Tick(float DeltaSeconds) override;

	/** Once, of a vehicle with a cockpit (IsCrewed). For the window, no camera of a drone sees it; for a live camera, the window doesn't, and the other cameras must
	    leave it out themselves (HideAll). */
	void Fit(const AVehicle& Of, bool bForWindow);

	/** Whether it is the one for this vehicle as it is now. */
	bool Suits(const AVehicle& Vehicle) const;

	/** Every frame: the instruments, where there are any. */
	void Show(const AVehicle& Own, const TMap<FString, TObjectPtr<AVehicle>>& All, const APlace& Place, double Dark);

	/** Adds every cockpit but this one to those that a camera doesn't see. */
	static void HideAll(UWorld* World, TArray<TObjectPtr<AActor>>& Hidden, const ACockpit* But = nullptr);

private:
	FAttitude::EKind What = FAttitude::Helicopter;
	UPROPERTY()
	TObjectPtr<USceneComponent> Wheel; // that the driver steers with
	double Steered = 0;
	Helicopter::FTurning Rotors;
	FInstruments Instruments;
	Jet::FHeadUp HeadUp;
	double Dimmed = 0;
};
