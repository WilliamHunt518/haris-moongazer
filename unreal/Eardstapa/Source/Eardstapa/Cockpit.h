#pragma once

#include "Attitude.h"
#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Cockpit.generated.h"

class UStaticMeshComponent;

/** What a pilot sees of the own vehicle: a canopy's frame, the coaming along the bottom, the nose, and a drone's front rotors.
    Its middle is the pilot's eye. No drone of this size has a pilot in it, so all of it is made up. */
UCLASS()
class ACockpit : public AActor
{
	GENERATED_BODY()

public:
	ACockpit();
	virtual void Tick(float DeltaSeconds) override;

	/** Once. For the window, no camera of a drone sees it; for a live camera, the window doesn't, and the other cameras must
	    leave it out themselves (HideAll). */
	void Fit(FAttitude::EKind Kind, bool bForWindow);

	/** Adds every cockpit but this one to those that a camera doesn't see. */
	static void HideAll(UWorld* World, TArray<TObjectPtr<AActor>>& Hidden, const ACockpit* But = nullptr);

private:
	UPROPERTY()
	TArray<TObjectPtr<UStaticMeshComponent>> Blades;
};
