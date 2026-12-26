#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Manners.generated.h"

/**
 * Leaves room for the browser and HARIS on the same computer. Uncapped, the window alone would take the whole graphics card.
 * Command line: -MaxFps=60 while the window is in front, -BackFps=30 while another program is, -NoView for no picture in the
 * window at all (as when it is minimised: the cameras go on), and -NormalPriority not to give way to other programs.
 */
UCLASS()
class AManners : public AActor
{
	GENERATED_BODY()

public:
	AManners();
	virtual void BeginPlay() override;
	virtual void Tick(float DeltaSeconds) override;

	/** Whether the window shows the world. Without it nothing draws what is only asked for "with the next frame". */
	static bool IsWorldShown(const UWorld* World);

private:
	void GiveWay() const;

	int32 Front = 60;
	int32 Back = 30;
	int32 Now = 0;
	bool bNoView = false;
};
