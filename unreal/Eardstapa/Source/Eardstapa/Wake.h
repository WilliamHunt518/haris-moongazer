#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Wake.generated.h"

class AVehicle;
class APlace;
class UMaterialInstanceDynamic;
class UProceduralMeshComponent;

/** The white water behind a boat that somebody drives: what its bow throws up to both sides, and what its motors churn. It is an
    actor of its own because a camera on the boat doesn't draw the boat. Only for the eye. */
UCLASS()
class AWake : public AActor
{
	GENERATED_BODY()

public:
	AWake();

	/** Every frame. */
	void Follow(const AVehicle& Boat, const APlace& Place, double Seconds);

private:
	struct FMark { FVector At, Right; double Fast, Age; };
	TArray<FMark> Marks; // where the boat was, the newest first

	UPROPERTY()
	TObjectPtr<UProceduralMeshComponent> Water;
	UPROPERTY()
	TObjectPtr<UMaterialInstanceDynamic> Foam;
};
